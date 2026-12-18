package app.lody.android.chat

import android.net.Uri
import app.lody.android.auth.Workspace
import app.lody.android.catalog.CatalogState
import app.lody.android.catalog.ConnectionPhase
import app.lody.android.home.AppPreferences
import app.lody.android.runtime.RoleSend
import app.lody.android.runtime.RuntimeResult
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.SendTextRequest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SessionOutboxDispatchTest {
    private val testScope = RuntimeScope("account", "workspace")

    private class MemoryStorage : OutboxStorage {
        private val entries = mutableMapOf<String, String>()
        override fun readAll(): Map<String, String> = entries.toMap()
        override fun write(key: String, value: String) { entries[key] = value }
        override fun remove(key: String) { entries.remove(key) }
        override fun clear() { entries.clear() }
    }

    private fun attachmentRecord(turnId: String): SessionOutbox.Record {
        val attachment = PendingAttachment(
            id = "att-1",
            uri = Uri.parse("file:///tmp/photo.png"),
            name = "photo.png",
            mime = "image/png",
            size = 128L,
            image = true,
        )
        return SessionOutbox.Record(
            scope = testScope,
            sessionId = "s1",
            turnId = turnId,
            text = "see photo",
            shownText = "see photo",
            shownReferences = emptyList(),
            quotes = emptyList(),
            files = listOf(attachment),
            previews = listOf(attachment.preview()),
            at = "2026-01-01T00:00:00Z",
            machineId = "m1",
            cliType = "builtin",
            agentType = "claude",
            resume = null,
            role = RoleSend.Inherit,
            agentConfigId = null,
            persist = true,
        )
    }

    @Test
    fun reconnectWakesTheRecordedMachineBeforeDispatchingTheWaitingTurnOnce() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val catalog = MutableStateFlow(CatalogState(workspace = Workspace("workspace", "Workspace")))
        val events = mutableListOf<String>()
        val outbox = SessionOutbox(
            storage = MemoryStorage(),
            tasks = CoroutineScope(dispatcher),
            catalog = catalog,
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> error("text only") },
            send = { _, request ->
                events += "send:${request.turnId}"
                RuntimeResult.Sent("accepted")
            },
            onExplicitMachineSend = { scope, machine ->
                assertEquals(testScope, scope)
                events += "wake:$machine"
            },
        )
        assertTrue(outbox.submit(attachmentRecord("waiting").copy(files = emptyList(), previews = emptyList())))
        assertEquals("waiting", outbox.record(testScope, "s1")?.phase)
        events.clear() // A wake requested before reconnect could not reach the cloud.
        catalog.value = catalog.value.copy(phase = ConnectionPhase.LIVE)
        catalog.value = catalog.value.copy(phase = ConnectionPhase.DISCONNECTED)
        catalog.value = catalog.value.copy(phase = ConnectionPhase.LIVE)
        assertEquals(listOf("wake:m1", "send:waiting"), events)
        assertEquals("sent", outbox.record(testScope, "s1")?.phase)
    }

    @Test
    fun dispatchedScrollsMatchPostUploadQueueDecisionWhenForegroundFlipsDuringUpload() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val catalog = MutableStateFlow(CatalogState(workspace = Workspace("workspace", "Workspace"), phase = ConnectionPhase.LIVE))
        var uploadGate = CompletableDeferred<List<JSONObject>>()
        val requests = mutableListOf<SendTextRequest>()
        val dispatched = mutableListOf<SessionOutbox.Dispatched>()

        val outbox = SessionOutbox(
            storage = MemoryStorage(),
            tasks = CoroutineScope(dispatcher),
            catalog = catalog,
            turnQuota = { _, _ -> null },
            upload = { _, _, _ -> uploadGate.await() },
            send = { _, req ->
                requests += req
                RuntimeResult.Sent("accepted")
            },
            sleep = { },
        )
        backgroundScope.launch(dispatcher) {
            outbox.dispatches.collect { dispatched += it }
        }

        // Case 1: busy/QUEUE at submit -> idle by the time attachment upload finishes -> direct send + scrolls.
        outbox.setForeground(
            testScope,
            "s1",
            SessionOutbox.Foreground(live = true, busy = true, streaming = true, steerable = true, queuedBehavior = AppPreferences.QUEUE),
        )
        assertTrue(outbox.submit(attachmentRecord("busy-to-idle")))
        assertTrue(dispatched.isEmpty())
        outbox.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true, busy = false, streaming = false))
        uploadGate.complete(emptyList())

        assertEquals(1, requests.size)
        assertFalse(requests[0].queue)
        assertEquals(listOf(SessionOutbox.Dispatched(testScope, "s1", "busy-to-idle", guide = false, queue = false)), dispatched)
        assertTrue(dispatched[0].scrollsToLatest)
        outbox.forget(testScope, "s1", "busy-to-idle")

        // Case 2: idle at submit -> busy/QUEUE by the time attachment upload finishes -> queued + no scroll.
        uploadGate = CompletableDeferred()
        assertTrue(outbox.submit(attachmentRecord("idle-to-busy")))
        assertEquals(1, dispatched.size)
        outbox.setForeground(
            testScope,
            "s1",
            SessionOutbox.Foreground(live = true, busy = true, streaming = true, steerable = true, queuedBehavior = AppPreferences.QUEUE),
        )
        uploadGate.complete(emptyList())

        assertEquals(2, requests.size)
        assertTrue(requests[1].queue)
        assertEquals(SessionOutbox.Dispatched(testScope, "s1", "idle-to-busy", guide = false, queue = true), dispatched[1])
        assertFalse(dispatched[1].scrollsToLatest)
        outbox.forget(testScope, "s1", "idle-to-busy")

        // Case 3: failed upload emits no Dispatched event.
        uploadGate = CompletableDeferred()
        outbox.setForeground(testScope, "s1", SessionOutbox.Foreground(live = true, busy = false, streaming = false))
        assertTrue(outbox.submit(attachmentRecord("upload-fails")))
        uploadGate.completeExceptionally(RuntimeException("network error"))

        assertEquals(2, requests.size)
        assertEquals(2, dispatched.size)
        assertEquals("failed", outbox.record(testScope, "s1")?.phase)
    }
}
