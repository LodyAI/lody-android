package app.lody.android.chat

import app.lody.android.home.ChatAttention
import app.lody.android.home.ChatListModel
import app.lody.android.runtime.AutomationAutoDeliverOptions
import app.lody.android.runtime.AutomationJson
import app.lody.android.runtime.AutomationSettings
import app.lody.android.runtime.CatalogAutoDelivery
import app.lody.android.runtime.CatalogJson
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.SessionAutomationCommand
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatAutomationTest {
    @Test fun catalogJsonRoundTripsAutoDeliveryAndDropsUnknownStates() {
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
                state = "stalled",
                reason = "request_blocked",
                blockReason = "permission_denied",
                prUrl = "https://github.com/LodyAI/Lody/pull/42",
                prIndex = 1,
                prTotal = 2,
                updatedAt = 1700000000000L,
            ),
            parsed.autoDelivery,
        )
        val saved = JSONObject().apply { CatalogJson.putSession(this, parsed) }
        val restored = CatalogJson.session(base, saved)
        assertEquals(parsed.autoDelivery, restored.autoDelivery)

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
            autoDelivery = CatalogAutoDelivery(state = "stalled", reason = "ci_limit", updatedAt = 1L),
        )
        assertEquals(ChatAttention.Waiting, ChatListModel.attention(stalled))
        assertEquals(ChatAttention.Running, ChatListModel.attention(stalled.copy(status = "running")))
        assertNull(ChatListModel.attention(stalled.copy(isTabClosed = true)))
        assertNull(ChatListModel.attention(stalled.copy(archived = true)))
    }

    @Test fun automationJsonEncodesCommandsAndParsesReplies() {
        val cfg = AutomationJson.command(
            SessionAutomationCommand.Configure(
                AutomationSettings(
                    recoverCapacity = true,
                    autoDeliverEnabled = true,
                    autoDeliver = AutomationAutoDeliverOptions(fixCi = true, resolveConflicts = false, merge = true, mergeMethod = "squash"),
                ),
            ),
        )
        assertEquals("configure", cfg.getString("action"))
        assertEquals("squash", cfg.getJSONObject("settings").getJSONObject("autoDeliver").getString("mergeMethod"))

        val reply = AutomationJson.reply(
            JSONObject()
                .put("ok", true)
                .put(
                    "waits",
                    JSONArray().put(
                        JSONObject()
                            .put("id", "w-1")
                            .put("sessionId", "s-1")
                            .put("reason", "Wait for CI")
                            .put("state", "waiting")
                            .put("nextCheckAt", 1700000060000L),
                    ),
                ),
        )
        assertEquals(true, reply.ok)
        assertEquals(1, reply.waits?.size)
        assertEquals("w-1", reply.waits?.first()?.id)
    }

    @Test fun shortPrLabelFormatsGitHubAndGitLabUrls() {
        assertEquals("LodyAI/Lody#42", AutomationPresentation.shortPrLabel("https://github.com/LodyAI/Lody/pull/42"))
        assertEquals("org/repo!7", AutomationPresentation.shortPrLabel("https://gitlab.com/org/repo/-/merge_requests/7"))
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
                app.lody.android.runtime.CatalogPullRequest(
                    repository = "LodyAI/Lody",
                    number = 31,
                    status = "open",
                    ci = "f",
                    merge = "c",
                ),
            ),
        )
        val withAuto = SessionInfoBar.of(session, "LodyAI/Lody", busy = false, canAutoDeliver = true)
        assertEquals(listOf(SessionInfoBar.Action.FixCi, SessionInfoBar.Action.Merge, SessionInfoBar.Action.AutoDeliver), withAuto.actions)
        val withoutAuto = SessionInfoBar.of(session, "LodyAI/Lody", busy = false, canAutoDeliver = false)
        assertEquals(listOf(SessionInfoBar.Action.FixCi, SessionInfoBar.Action.Merge), withoutAuto.actions)
    }
}
