package app.lody.android.notifications

import app.lody.android.auth.Account
import app.lody.android.auth.AccountContext
import app.lody.android.auth.AuthState
import app.lody.android.auth.Credential
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.catalog.CatalogState
import app.lody.android.catalog.ConnectionPhase
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.CatalogSnapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ConversationLiveActivitiesTest {
    private class MemoryStorage : LiveActivityStorage {
        var state: ConversationActivityPolicy.LiveActivityState? = null
        var provider: String? = null
        override fun readState() = state
        override fun writeState(state: ConversationActivityPolicy.LiveActivityState?) { this.state = state }
        override fun readConfirmedProvider() = provider
        override fun writeConfirmedProvider(provider: String?) { this.provider = provider }
        override fun clear() { state = null; provider = null }
    }

    private class FakePresenter(var authorized: Boolean = true) : LiveActivityPresenter {
        val shown = mutableListOf<Pair<ConversationActivityPolicy.LiveActivityState, String>>()
        var cancelCount = 0
        override fun areNotificationsEnabled() = authorized
        override fun show(state: ConversationActivityPolicy.LiveActivityState, userId: String) {
            shown.add(state to userId)
        }
        override fun cancel() { cancelCount += 1 }
    }

    private fun workspace(id: String = "ws-1", mode: WorkspaceContentMode = WorkspaceContentMode.PLAINTEXT) =
        Workspace(id = id, name = "Team", slug = "team", contentMode = mode)

    private fun account(id: String = "user-1", workspaces: List<Workspace> = listOf(workspace())) =
        Account(id = id, name = "Alice", workspaces = workspaces)

    private fun session(
        id: String,
        title: String,
        status: String,
        userId: String = "user-1",
        lastMessageAt: Long = 10_000L,
        lastReadAt: Long? = null,
        archived: Boolean = false,
        isTabClosed: Boolean = false,
        awaitingUserSince: Long? = null,
    ) = CatalogSession(
        id = id,
        machineId = "m-1",
        projectId = "p-1",
        title = title,
        status = status,
        archived = archived,
        pinned = false,
        createdAt = "2026-12-11T00:00:00Z",
        lastMessageAt = lastMessageAt,
        lastReadAt = lastReadAt,
        awaitingUserSince = awaitingUserSince,
        userId = userId,
        agentType = "codex",
        isTabClosed = isTabClosed,
    )

    private fun remotePayload(
        userId: String = "user-1",
        workspaceId: String = "ws-1",
        event: String = "update",
        retainSummary: String = "0",
        running: Int = 1,
        permission: Int = 0,
        question: Int = 0,
        unread: Int = 0,
        updatedAt: Long = 20_000L,
        items: JSONArray = JSONArray().put(
            JSONObject()
                .put("id", "sess-1")
                .put("status", if (permission > 0) "permission" else "running")
                .put("title", "Fix login")
                .put("agentLogoKind", "codex")
                .put("agentLogoText", "CX")
                .put("updatedAt", updatedAt)
                .apply {
                    if (permission > 0) {
                        put("permissionRequestId", "req-1")
                        put("permissionCommand", "git status")
                    }
                },
        ),
    ): Map<String, String> = mapOf(
        "type" to "live_activity",
        "version" to "1",
        "event" to event,
        "retainSummary" to retainSummary,
        "recipientUserId" to userId,
        "activityId" to ConversationActivityPolicy.expectedActivityId(workspaceId, userId),
        "workspaceId" to workspaceId,
        "workspaceName" to "Team",
        "workspaceSlug" to "team",
        "totalCount" to (running + permission + question + unread).toString(),
        "permissionCount" to permission.toString(),
        "questionCount" to question.toString(),
        "runningCount" to running.toString(),
        "unreadCount" to unread.toString(),
        "updatedAt" to updatedAt.toString(),
        "staleSeconds" to "7200",
        "items" to items.toString(),
    )

    @Test
    fun `wire parser validates exact backend contract, ignores legacy permission fields, and rejects malformed or mismatched activityId`() {
        val valid = LiveActivityWireParser.parse(remotePayload(permission = 1, running = 0))
        assertNotNull(valid)
        assertEquals(RemoteLiveActivityMessage.Event.UPDATE, valid!!.event)
        assertEquals(1, valid.statusCounts.permission)
        assertEquals(ConversationActivityPolicy.ActivityStatus.PERMISSION, valid.items.single().status)
        assertEquals("sess-1", valid.items.single().id)
        assertEquals("Fix login", valid.items.single().title)

        assertNull(LiveActivityWireParser.parse(remotePayload() + ("type" to "other")))
        assertNull(LiveActivityWireParser.parse(remotePayload() + ("version" to "2")))
        assertNull(LiveActivityWireParser.parse(remotePayload() + ("activityId" to "lody-conversations:v5:ws-1:other-user")))
        assertNull(LiveActivityWireParser.parse(remotePayload() + ("items" to "{not-json")))
    }

    @Test
    fun `storage JSON round-trip preserves lifecycle and decodes legacy persisted permission fields cleanly`() {
        val state = ConversationActivityPolicy.LiveActivityState(
            activityId = ConversationActivityPolicy.expectedActivityId("ws-1", "user-1"),
            workspaceId = "ws-1",
            workspaceName = "Team",
            workspaceSlug = "team",
            lifecycle = ConversationActivityPolicy.ActivityLifecycle.ACTIVE,
            totalCount = 2,
            statusCounts = ConversationActivityPolicy.StatusCounts(permission = 1, running = 1),
            items = listOf(
                ConversationActivityPolicy.ActivityItem(
                    id = "s-1",
                    status = ConversationActivityPolicy.ActivityStatus.PERMISSION,
                    title = "Run migration",
                    agentLogoKind = "claude",
                    agentLogoText = "CC",
                    updatedAt = 123_456L,
                ),
            ),
            updatedAt = 123_456L,
            staleAtMs = 999_999L,
        )
        val encoded = SharedPrefsLiveActivityStorage.encode(state)
        assertEquals(state, SharedPrefsLiveActivityStorage.decode(encoded))

        // Simulate state persisted by a previous app version carrying removed lock-screen approval fields.
        val legacyItem = encoded.getJSONArray("items").getJSONObject(0)
            .put("permissionRequestId", "req-9")
            .put("permissionCommand", "pnpm db:migrate")
            .put("permissionResponseState", "sending")
        assertNotNull(legacyItem)
        assertEquals(state, SharedPrefsLiveActivityStorage.decode(encoded))
    }

    @Test
    fun `stabilizeOrder pins same-status active sessions and promotes urgent status immediately`() {
        val existing = listOf(
            ConversationActivityPolicy.ActivityItem("a", ConversationActivityPolicy.ActivityStatus.RUNNING, "A"),
            ConversationActivityPolicy.ActivityItem("b", ConversationActivityPolicy.ActivityStatus.RUNNING, "B"),
        )
        val candidates = listOf(
            ConversationActivityPolicy.CandidateRow("b", ConversationActivityPolicy.ActivityStatus.RUNNING, 2, 50_000L),
            ConversationActivityPolicy.CandidateRow("a", ConversationActivityPolicy.ActivityStatus.RUNNING, 2, 10_000L),
            ConversationActivityPolicy.CandidateRow("c", ConversationActivityPolicy.ActivityStatus.PERMISSION, 1, 5_000L),
        )
        val ordered = ConversationActivityPolicy.stabilizeOrder(candidates, existing, limit = 4)
        assertEquals(listOf("c", "a", "b"), ordered.map { it.id })
    }

    @Test
    fun `cold-start FCM remote push displays for matching plaintext account and rejects E2EE or wrong user`() = runTest {
        val storage = MemoryStorage().apply { provider = SharedPrefsLiveActivityStorage.PROVIDER_SELF_HOSTED }
        val presenter = FakePresenter()
        val authFlow = MutableStateFlow(AuthState()) // Cold process: not yet restored in memory
        val catalogFlow = MutableStateFlow(CatalogState())
        var pinModes = mapOf("ws-1" to WorkspaceContentMode.PLAINTEXT, "ws-e2ee" to WorkspaceContentMode.E2EE)
        val savedAccount = account(
            id = "user-1",
            workspaces = listOf(workspace("ws-1", WorkspaceContentMode.PLAINTEXT), workspace("ws-e2ee", WorkspaceContentMode.E2EE)),
        )
        var savedCredential: Credential? = Credential("better-auth-token")
        var clock = 20_000L

        val coordinator = ConversationLiveActivities(
            storage = storage,
            presenter = presenter,
            isPreferenceEnabled = { true },
            isDirectPushActive = { false },
            workspaceModePin = { id -> pinModes[id] ?: WorkspaceContentMode.UNKNOWN },
            readStoredAccountContext = { AccountContext(savedAccount, "ws-1") },
            readStoredCredential = { savedCredential },
            authState = authFlow,
            catalogState = catalogFlow,
            scope = this,
            now = { clock },
        )

        // Matching plaintext workspace succeeds on cold start
        assertTrue(coordinator.onRemotePush(remotePayload(userId = "user-1", workspaceId = "ws-1", updatedAt = 20_000L)))
        assertEquals(1, presenter.shown.size)
        assertEquals(ConversationActivityPolicy.ActivityLifecycle.ACTIVE, presenter.shown.last().first.lifecycle)

        // Out-of-order older push is ignored
        assertFalse(coordinator.onRemotePush(remotePayload(userId = "user-1", workspaceId = "ws-1", updatedAt = 19_000L)))
        assertEquals(1, presenter.shown.size)

        // Wrong recipient user is rejected
        assertFalse(coordinator.onRemotePush(remotePayload(userId = "other-user", workspaceId = "ws-1", updatedAt = 21_000L)))
        assertEquals(1, presenter.shown.size)

        // E2EE workspace fails closed
        assertFalse(coordinator.onRemotePush(remotePayload(userId = "user-1", workspaceId = "ws-e2ee", updatedAt = 22_000L)))
        assertEquals(1, presenter.shown.size)

        // End with retainSummary=1 transitions to ENDED completed summary
        val unreadItems = JSONArray().put(
            JSONObject().put("id", "sess-1").put("status", "unread").put("title", "Fix login").put("agentLogoKind", "codex").put("agentLogoText", "CX").put("updatedAt", 25_000L),
        )
        assertTrue(coordinator.onRemotePush(remotePayload(event = "end", retainSummary = "1", running = 0, unread = 1, updatedAt = 25_000L, items = unreadItems)))
        assertEquals(ConversationActivityPolicy.ActivityLifecycle.ENDED, presenter.shown.last().first.lifecycle)

        // End with retainSummary=0 cancels notification and clears storage
        assertTrue(coordinator.onRemotePush(remotePayload(event = "end", retainSummary = "0", running = 0, unread = 0, updatedAt = 26_000L, items = JSONArray())))
        assertNull(storage.state)
        assertTrue(presenter.cancelCount >= 1)

        // Logged out (missing credential) rejects cold-start push
        savedCredential = null
        assertFalse(coordinator.onRemotePush(remotePayload(userId = "user-1", workspaceId = "ws-1", updatedAt = 30_000L)))
    }

    @Test
    fun `foreground catalog reconciles active to ended summary, respects coalescing, and fences E2EE`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val testScope = TestScope(dispatcher)
        val storage = MemoryStorage()
        val presenter = FakePresenter()
        val ws = workspace("ws-1", WorkspaceContentMode.PLAINTEXT)
        val authFlow = MutableStateFlow(AuthState(account = account("user-1", listOf(ws)), verified = true))
        val catalogFlow = MutableStateFlow(
            CatalogState(
                workspace = ws,
                phase = ConnectionPhase.LIVE,
                snapshot = CatalogSnapshot(
                    revision = 1L,
                    projects = emptyList(),
                    sessions = listOf(session("s-1", "Build feature", "running", lastMessageAt = 10_000L)),
                    machineIds = emptyList(),
                ),
                syncedAt = 10_000L,
            ),
        )
        var clock = 10_000L

        val coordinator = ConversationLiveActivities(
            storage = storage,
            presenter = presenter,
            isPreferenceEnabled = { true },
            isDirectPushActive = { true },
            workspaceModePin = { id -> if (id == "ws-1") WorkspaceContentMode.PLAINTEXT else WorkspaceContentMode.E2EE },
            readStoredAccountContext = { null },
            readStoredCredential = { null },
            authState = authFlow,
            catalogState = catalogFlow,
            scope = testScope,
            now = { clock },
        )

        // Initial reconcile starts active live update
        coordinator.reconcileFromCatalog(flushingForBackground = false)
        assertEquals(1, presenter.shown.size)
        assertEquals("Build feature", presenter.shown.last().first.items.single().title)

        // Non-urgent title rename 2s later is coalesced (deferred)
        clock = 12_000L
        catalogFlow.value = catalogFlow.value.copy(
            snapshot = CatalogSnapshot(
                revision = 2L,
                projects = emptyList(),
                sessions = listOf(session("s-1", "Build feature (updated)", "running", lastMessageAt = 12_000L)),
                machineIds = emptyList(),
            ),
            syncedAt = 12_000L,
        )
        coordinator.reconcileFromCatalog(flushingForBackground = false)
        assertEquals(1, presenter.shown.size)

        // After 15s coalesce window elapses, deferred update fires
        clock = 26_000L
        testScope.advanceTimeBy(14_000L)
        testScope.runCurrent()
        assertEquals(2, presenter.shown.size)
        assertEquals("Build feature (updated)", presenter.shown.last().first.items.single().title)

        // When running finishes and remains unread, transitions to ENDED completed summary
        clock = 30_000L
        catalogFlow.value = catalogFlow.value.copy(
            snapshot = CatalogSnapshot(
                revision = 3L,
                projects = emptyList(),
                sessions = listOf(session("s-1", "Build feature (updated)", "idle", lastMessageAt = 30_000L, lastReadAt = 10_000L)),
                machineIds = emptyList(),
            ),
            syncedAt = 30_000L,
        )
        coordinator.reconcileFromCatalog(flushingForBackground = false)
        assertEquals(3, presenter.shown.size)
        assertEquals(ConversationActivityPolicy.ActivityLifecycle.ENDED, presenter.shown.last().first.lifecycle)

        // Switching to an E2EE workspace immediately dismisses the notification
        val e2eeWs = workspace("ws-e2ee", WorkspaceContentMode.E2EE)
        catalogFlow.value = CatalogState(workspace = e2eeWs, phase = ConnectionPhase.LIVE, syncedAt = 31_000L)
        coordinator.reconcileFromCatalog(flushingForBackground = false)
        assertNull(storage.state)
        assertEquals(1, presenter.cancelCount)
    }
}
