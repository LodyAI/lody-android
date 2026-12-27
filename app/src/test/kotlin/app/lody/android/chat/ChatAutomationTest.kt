package app.lody.android.chat

import app.lody.android.R
import app.lody.android.home.ChatAttention
import app.lody.android.home.ChatListModel
import app.lody.android.runtime.ProviderUsage
import app.lody.android.runtime.ProviderUsageConfig
import app.lody.android.runtime.AutoDeliverMergeMethod
import app.lody.android.runtime.AutoDeliveryState
import app.lody.android.runtime.AutomationAutoDeliverOptions
import app.lody.android.runtime.AutomationJson
import app.lody.android.runtime.AutomationSettings
import app.lody.android.runtime.AutomationWait
import app.lody.android.runtime.AutomationWaitContinuation
import app.lody.android.runtime.CatalogAutoDelivery
import app.lody.android.runtime.CatalogJson
import app.lody.android.runtime.CatalogPullRequest
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.SessionAutomationCommand
import app.lody.android.runtime.SessionAutomationReply
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatAutomationTest {
    private val scope = RuntimeScope("u-1", "ws-1")

    @Test fun catalogJsonRoundTripsTypedAutoDeliveryAndDropsUnknownStates() {
        val base = CatalogSession("s-1", "m-1", "github:LodyAI/Lody", "Fix CI", "idle", false, false, "2026-12-01T00:00:00Z")
        val raw = JSONObject().put(
            "autoDelivery",
            JSONObject()
                .put("state", "stalled")
                .put("reason", "request_blocked")
                .put("blockReason", "permission_denied")
                .put("prUrl", "https://github.com/LodyAI/Lody/pull/42")
                .put("prIndex", 1)
                .put("prTotal", 2)
                .put("updatedAt", 1700000000000L),
        )
        val parsed = CatalogJson.session(base, raw)
        assertEquals(
            CatalogAutoDelivery(
                state = AutoDeliveryState.Stalled,
                reason = "request_blocked",
                blockReason = "permission_denied",
                prUrl = "https://github.com/LodyAI/Lody/pull/42",
                prIndex = 1,
                prTotal = 2,
                updatedAt = 1700000000000L,
            ),
            parsed.autoDelivery,
        )
        val saved = CatalogJson.putSession(parsed)
        assertEquals(parsed.autoDelivery, CatalogJson.session(base, saved).autoDelivery)

        val invalid = CatalogJson.session(base, JSONObject().put("autoDelivery", JSONObject().put("state", "bogus")))
        assertNull(invalid.autoDelivery)
    }

    @Test fun stalledAutoDeliverySurfacesAttentionWithoutMaskingLiveWork() {
        val stalled = CatalogSession(
            id = "s-1",
            machineId = "m-1",
            projectId = "github:LodyAI/Lody",
            title = "PR",
            status = "idle",
            archived = false,
            pinned = false,
            createdAt = "2026-12-01T00:00:00Z",
            autoDelivery = CatalogAutoDelivery(state = AutoDeliveryState.Stalled, reason = "ci_limit", updatedAt = 1L),
        )
        assertEquals(ChatAttention.Waiting, ChatListModel.attention(stalled))
        assertEquals(ChatAttention.Running, ChatListModel.attention(stalled.copy(status = "running")))
        assertNull(ChatListModel.attention(stalled.copy(isTabClosed = true)))
        assertNull(ChatListModel.attention(stalled.copy(archived = true)))
    }

    @Test fun automationJsonHandlesUnknownMergeMethodsAndMalformedWaits() {
        val cfg = AutomationJson.command(
            SessionAutomationCommand.Configure(
                AutomationSettings(
                    recoverCapacity = true,
                    autoDeliverEnabled = true,
                    autoDeliver = AutomationAutoDeliverOptions(mergeMethod = AutoDeliverMergeMethod.Squash),
                ),
            ),
        )
        assertEquals("squash", cfg.getJSONObject("settings").getJSONObject("autoDeliver").getString("mergeMethod"))

        val reply = AutomationJson.reply(
            JSONObject()
                .put("ok", true)
                .put(
                    "waits",
                    JSONArray()
                        .put(JSONObject().put("id", "missing-fields"))
                        .put(
                            JSONObject()
                                .put("id", "w-1")
                                .put("sessionId", "s-1")
                                .put("state", "waiting")
                                .put("nextCheckAt", 1700000060000L),
                        ),
                )
                .put(
                    "settings",
                    JSONObject()
                        .put("autoDeliverEnabled", true)
                        .put("autoDeliver", JSONObject().put("mergeMethod", "unknown_future")),
                ),
        )
        assertEquals(listOf("w-1"), reply.waits?.map { it.id })
        assertEquals(AutoDeliverMergeMethod.Auto, reply.settings?.autoDeliver?.mergeMethod)
    }

    @Test fun describeWaitSpecFiltersTerminalAndGatesStoppedNudge() {
        val stopped = AutomationWait(
            id = "w-stop",
            sessionId = "s-1",
            reason = "Resume review",
            state = "matched",
            nextCheckAt = 1_000L,
            continuation = AutomationWaitContinuation("blocked", "target_stopped"),
        )
        val live = AutomationPresentation.describeWaitSpec(stopped, statusUnavailable = false)
        assertEquals(AutomationNoteTone.Attention, live?.tone)
        assertEquals(R.string.automation_continuation_detail_blocked_stopped, live?.detailRes)
        assertEquals(true, live?.isStoppedNudge)
        assertEquals(true, live?.canCancel)

        val stale = AutomationPresentation.describeWaitSpec(stopped, statusUnavailable = true)
        assertEquals(R.string.automation_continuation_status_unavailable, stale?.detailRes)
        assertEquals(false, stale?.isStoppedNudge)

        val running = AutomationWait(
            id = "w-run",
            sessionId = "s-1",
            state = "matched",
            nextCheckAt = 1_000L,
            continuation = AutomationWaitContinuation("running"),
        )
        assertEquals(false, AutomationPresentation.describeWaitSpec(running, statusUnavailable = false)?.canCancel)

        assertNull(AutomationPresentation.describeWaitSpec(stopped.copy(state = "expired"), statusUnavailable = false))
        assertNull(
            AutomationPresentation.describeWaitSpec(
                stopped.copy(continuation = AutomationWaitContinuation("settled")),
                statusUnavailable = false,
            ),
        )
        assertNull(
            AutomationPresentation.describeWaitSpec(
                stopped.copy(continuation = AutomationWaitContinuation("superseded")),
                statusUnavailable = false,
            ),
        )
    }

    @Test fun quotaRecoveryAndOpenPrOptionsFollowCatalogRules() {
        val codex = CatalogSession("s-1", "m-1", "github:a/b", "T", "idle", false, false, "2026-12-01T00:00:00Z", agentType = "codex")
        assertTrue(AutomationPresentation.isQuotaRecoverySupported(codex, emptyMap()))

        val claude = codex.copy(agentType = "claude", agentConfigId = "cfg-1")
        val eligible = mapOf(
            "m-1" to ProviderUsage(
                configs = listOf(ProviderUsageConfig(id = "cfg-1", provider = "claude", eligible = true, rateLimitsAvailable = true, name = "Claude")),
                quotas = emptyList(),
            ),
        )
        val ineligible = mapOf(
            "m-1" to ProviderUsage(
                configs = listOf(ProviderUsageConfig(id = "cfg-1", provider = "claude", eligible = true, rateLimitsAvailable = false, name = "Claude")),
                quotas = emptyList(),
            ),
        )
        assertTrue(AutomationPresentation.isQuotaRecoverySupported(claude, eligible))
        assertFalse(AutomationPresentation.isQuotaRecoverySupported(claude, ineligible))

        val sessionWithPrs = codex.copy(
            pullRequests = listOf(
                CatalogPullRequest("LodyAI/Lody", 31, "open", url = "https://github.com/LodyAI/Lody/pull/31"),
                CatalogPullRequest("LodyAI/Lody", 31, "open", url = "https://github.com/LodyAI/Lody/pull/31"),
                CatalogPullRequest("LodyAI/Lody", 32, "merged", url = "https://github.com/LodyAI/Lody/pull/32"),
                CatalogPullRequest("LodyAI/lody-ios", 12, "draft"),
            ),
        )
        val options = AutomationPresentation.openPullRequestOptions(sessionWithPrs)
        assertEquals(
            listOf(
                AutoDeliveryPullRequestOption("https://github.com/LodyAI/Lody/pull/31", "LodyAI/Lody#31"),
                AutoDeliveryPullRequestOption("https://github.com/LodyAI/lody-ios/pull/12", "LodyAI/lody-ios#12"),
            ),
            options,
        )
    }

    @Test fun controllerFencesStaleSettingsPollAndTargetSwitches() = runTest {
        val firstSettingsGate = CompletableDeferred<SessionAutomationReply>()
        val cancelGate = CompletableDeferred<SessionAutomationReply>()
        val sleepDelays = mutableListOf<Long>()
        val errors = mutableListOf<Int>()
        var listCalls = 0
        val wait = AutomationWait("w-1", "s-a", "CI", "waiting", nextCheckAt = 1_045_000L)

        val controller = SessionAutomationController(
            scope = this,
            call = { _, sid, cmd ->
                when (cmd) {
                    SessionAutomationCommand.ListWaits -> {
                        listCalls++
                        SessionAutomationReply(ok = true, waits = if (sid == "s-a") listOf(wait) else emptyList())
                    }
                    SessionAutomationCommand.GetSettings -> {
                        if (sid == "s-a" && !firstSettingsGate.isCompleted) firstSettingsGate.await()
                        else SessionAutomationReply(ok = true, settings = AutomationSettings(recoverCapacity = false))
                    }
                    is SessionAutomationCommand.Configure ->
                        SessionAutomationReply(ok = true, settings = cmd.settings)
                    is SessionAutomationCommand.Cancel -> cancelGate.await()
                }
            },
            resumeCollaborationCall = { _, _ -> },
            nowMs = { 1_000_000L },
            sleep = { delayMs ->
                sleepDelays.add(delayMs)
                CompletableDeferred<Unit>().await()
            },
            onError = { errors.add(it) },
        )

        // 1. Start foreground load; while GetSettings is in-flight, Configure writes recoverCapacity=true.
        //    The late GetSettings reply (recoverCapacity=false) MUST NOT overwrite the fresh write.
        controller.setForeground(true)
        controller.sync(scope, "s-a", supported = true, autoDelivery = null)
        advanceUntilIdle()
        assertEquals(1, listCalls)

        controller.configure(AutomationSettings(recoverCapacity = true))
        advanceUntilIdle()
        assertEquals(true, controller.state.value.settings?.recoverCapacity)

        firstSettingsGate.complete(SessionAutomationReply(ok = true, settings = AutomationSettings(recoverCapacity = false)))
        advanceUntilIdle()
        assertEquals(true, controller.state.value.settings?.recoverCapacity)
        assertTrue(sleepDelays.contains(47_000L))

        // 2. Switching target mid-mutation resets busy immediately; a late failure from s-a is reported
        //    without touching s-b.
        controller.cancelWait("w-1")
        advanceUntilIdle()
        assertTrue(controller.state.value.busy)

        controller.sync(scope, "s-b", supported = true, autoDelivery = null)
        advanceUntilIdle()
        assertFalse(controller.state.value.busy)
        assertTrue(controller.state.value.waits.isEmpty())

        cancelGate.complete(SessionAutomationReply(ok = false, error = "late"))
        advanceUntilIdle()
        assertFalse(controller.state.value.busy)
        assertFalse(controller.state.value.listError)
        assertEquals(1, errors.size)

        // 3. Backgrounding stops timers; returning to foreground triggers a fresh read.
        val beforeBg = listCalls
        controller.setForeground(false)
        controller.setForeground(true)
        advanceUntilIdle()
        assertEquals(beforeBg + 1, listCalls)

        controller.close()
    }

    @Test fun configureShowsTheChoiceAtOnceAndRestoresTheConfirmedOneOnFailure() = runTest {
        val replies = ArrayDeque(listOf(CompletableDeferred<SessionAutomationReply>(), CompletableDeferred()))
        val pending = replies.toList()
        val sent = mutableListOf<String>()
        val errors = mutableListOf<Int>()
        val controller = SessionAutomationController(
            scope = this,
            call = { _, sid, cmd ->
                when (cmd) {
                    SessionAutomationCommand.ListWaits -> SessionAutomationReply(ok = true, waits = emptyList())
                    SessionAutomationCommand.GetSettings ->
                        SessionAutomationReply(ok = true, settings = AutomationSettings(recoverCapacity = false, autoDeliverEnabled = false))
                    is SessionAutomationCommand.Configure -> { sent += sid; replies.removeFirst().await() }
                    is SessionAutomationCommand.Cancel -> SessionAutomationReply(ok = true)
                }
            },
            resumeCollaborationCall = { _, _ -> },
            nowMs = { 1_000_000L },
            sleep = { CompletableDeferred<Unit>().await() },
            onError = { errors.add(it) },
        )
        controller.setForeground(true)
        controller.sync(scope, "s-a", supported = true, autoDelivery = null)
        advanceUntilIdle()

        // Both choices show while the computer has answered neither.
        controller.configure(AutomationSettings(autoDeliverEnabled = true))
        controller.configure(AutomationSettings(recoverCapacity = true))
        assertEquals(true, controller.state.value.settings?.autoDeliverEnabled)
        assertEquals(true, controller.state.value.settings?.recoverCapacity)

        // The first fails: only once the second fails too is nothing left to wait for.
        pending[0].complete(SessionAutomationReply(ok = false, error = "offline"))
        advanceUntilIdle()
        assertEquals(true, controller.state.value.settings?.recoverCapacity)
        pending[1].complete(SessionAutomationReply(ok = false, error = "offline"))
        advanceUntilIdle()
        assertEquals(false, controller.state.value.settings?.autoDeliverEnabled)
        assertEquals(false, controller.state.value.settings?.recoverCapacity)
        assertEquals(2, errors.size)

        // A choice confirmed just before leaving still reaches its own conversation.
        replies += CompletableDeferred(SessionAutomationReply(ok = true, settings = AutomationSettings(autoDeliverEnabled = true)))
        controller.configure(AutomationSettings(autoDeliverEnabled = true))
        controller.sync(scope, "s-b", supported = true, autoDelivery = null)
        advanceUntilIdle()
        assertEquals(listOf("s-a", "s-a", "s-a"), sent)
        assertEquals(false, controller.state.value.settings?.autoDeliverEnabled)
        controller.close()
    }

    @Test fun infoBarAppendsAutoDeliverLastWhenEligible() {
        val session = CatalogSession(
            id = "s-1",
            title = "Fix CI",
            status = "idle",
            archived = false,
            pinned = false,
            projectId = "github:LodyAI/Lody",
            machineId = "m-1",
            createdAt = "2026-12-01T00:00:00Z",
            pullRequests = listOf(
                CatalogPullRequest(
                    repository = "LodyAI/Lody",
                    number = 31,
                    status = "open",
                    ci = "f",
                    merge = "c",
                ),
            ),
        )
        assertEquals(
            listOf(SessionInfoBar.Action.FixCi, SessionInfoBar.Action.Merge, SessionInfoBar.Action.AutoDeliver),
            SessionInfoBar.of(session, "LodyAI/Lody", busy = false, canAutoDeliver = true).actions,
        )
        assertEquals(
            listOf(SessionInfoBar.Action.FixCi, SessionInfoBar.Action.Merge),
            SessionInfoBar.of(session, "LodyAI/Lody", busy = false, canAutoDeliver = false).actions,
        )
    }
}
