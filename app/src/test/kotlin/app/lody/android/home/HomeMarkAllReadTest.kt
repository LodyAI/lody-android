package app.lody.android.home

import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.RuntimeCommand
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.StatusTier
import app.lody.android.runtime.StatusView
import app.lody.android.runtime.StatusViewLayout
import app.lody.android.runtime.StatusViewRow
import app.lody.android.runtime.rust.encodeRustRuntimeCommand
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeMarkAllReadTest {
    private fun session(
        id: String,
        machineId: String = "m1",
        userId: String? = "alice",
        archived: Boolean = false,
        parentSessionId: String? = null,
        childSessionPlacement: String? = null,
        isTabClosed: Boolean = false,
        lastMessageAt: Long? = null,
        lastReadAt: Long? = null,
        snoozedUntil: Long? = null,
    ) = CatalogSession(
        id = id,
        machineId = machineId,
        projectId = "p1",
        title = id,
        status = "idle",
        archived = archived,
        pinned = false,
        createdAt = "2026-01-01T00:00:00Z",
        lastMessageAt = lastMessageAt,
        lastReadAt = lastReadAt,
        snoozedUntil = snoozedUntil,
        userId = userId,
        parentSessionId = parentSessionId,
        childSessionPlacement = childSessionPlacement,
        isTabClosed = isTabClosed,
    )

    @Test fun planOrdersUnreadOpenChildTabsBeforeParentAndExcludesClosedSidePanelAndArchived() {
        val snapshot = CatalogSnapshot(
            revision = 1,
            machineIds = emptyList(),
            projects = emptyList(),
            sessions = listOf(
                session("c1", lastMessageAt = 200L, lastReadAt = 100L),
                session("c1-tab-open", parentSessionId = "c1", lastMessageAt = 250L, lastReadAt = 100L),
                session("c1-tab-closed", parentSessionId = "c1", isTabClosed = true, lastMessageAt = 300L, lastReadAt = 100L),
                session("c1-side-panel", parentSessionId = "c1", childSessionPlacement = "side-panel", lastMessageAt = 310L, lastReadAt = 100L),
                session("c2", lastMessageAt = 200L, lastReadAt = 200L),
                session("c2-tab-open", parentSessionId = "c2", lastMessageAt = 260L, lastReadAt = 150L),
                session("c3", lastMessageAt = 100L, lastReadAt = 100L),
                session("c4", archived = true, lastMessageAt = 500L, lastReadAt = 100L),
            ),
        )

        val plan = ChatListModel.markAllReadPlan(snapshot, now = 1000L)
        assertEquals(2, plan.conversationCount)
        assertEquals(
            listOf(
                ChatListModel.ReadReceipt("c1-tab-open", 250L),
                ChatListModel.ReadReceipt("c1", 200L),
                ChatListModel.ReadReceipt("c2-tab-open", 260L),
            ),
            plan.receipts,
        )
    }

    @Test fun planIncludesWokenSnoozeAndSkipsFutureSnooze() {
        val snapshot = CatalogSnapshot(
            revision = 1,
            machineIds = emptyList(),
            projects = emptyList(),
            sessions = listOf(
                session("woken", lastMessageAt = 150L, lastReadAt = 200L, snoozedUntil = 500L),
                session("future", lastMessageAt = 150L, lastReadAt = 200L, snoozedUntil = 2000L),
                session("woken-read", lastMessageAt = 150L, lastReadAt = 600L, snoozedUntil = 500L),
            ),
            statusView = StatusView(
                nowMs = 1000L,
                mine = StatusViewLayout(
                    focus = listOf(
                        StatusViewRow("woken", StatusTier.Focus, activityAt = 500L, unread = true, woken = true),
                        StatusViewRow("woken-read", StatusTier.Focus, activityAt = 500L, unread = false),
                    ),
                    later = listOf(
                        StatusViewRow("future", StatusTier.Later, activityAt = 150L, unread = false, snoozedUntil = 2000L),
                    ),
                ),
                team = StatusViewLayout(
                    focus = listOf(
                        StatusViewRow("woken", StatusTier.Focus, activityAt = 500L, unread = true, woken = true),
                        StatusViewRow("woken-read", StatusTier.Focus, activityAt = 500L, unread = false),
                    ),
                    later = listOf(
                        StatusViewRow("future", StatusTier.Later, activityAt = 150L, unread = false, snoozedUntil = 2000L),
                    ),
                ),
            ),
        )

        val plan = ChatListModel.markAllReadPlan(snapshot, owner = "alice", now = 1000L)
        assertEquals(1, plan.conversationCount)
        assertEquals(listOf(ChatListModel.ReadReceipt("woken", 500L)), plan.receipts)
    }

    @Test fun planHonorsScopeAndMachineOwnerFilters() {
        val snapshot = CatalogSnapshot(
            revision = 1,
            machineIds = emptyList(),
            projects = emptyList(),
            sessions = listOf(
                session("alice-m1", machineId = "m1", userId = "alice", lastMessageAt = 200L, lastReadAt = 100L),
                session("alice-m2", machineId = "m2", userId = "alice", lastMessageAt = 210L, lastReadAt = 100L),
                session("bob-m1", machineId = "m1", userId = "bob", lastMessageAt = 220L, lastReadAt = 100L),
            ),
        )

        val mine = ChatListModel.markAllReadPlan(snapshot, owner = "alice", now = 1000L)
        assertEquals(2, mine.conversationCount)
        assertEquals(setOf("alice-m1", "alice-m2"), mine.receipts.map { it.sessionId }.toSet())

        val filtered = ChatListModel.markAllReadPlan(
            snapshot,
            owner = null,
            machineIds = setOf("m1"),
            ownerIds = setOf("bob"),
            now = 1000L,
        )
        assertEquals(1, filtered.conversationCount)
        assertEquals(listOf(ChatListModel.ReadReceipt("bob-m1", 220L)), filtered.receipts)
    }

    @Test fun encodeRustRuntimeCommandRoutesMarkReadAndMarkUnreadToRuntimeNamespace() {
        val scope = RuntimeScope("u1", "ws1")

        val readJson = JSONObject(
            encodeRustRuntimeCommand(scope, RuntimeCommand.MarkRead("s1", lastReadAt = 12345L, seenFailedUserMsgId = "m9")),
        )
        val readCmd = readJson.getJSONObject("command")
        assertEquals("extended", readCmd.getString("domain"))
        assertEquals("runtime", readCmd.getString("namespace"))
        assertEquals("markSessionRead", readCmd.getString("action"))
        val readPayload = readCmd.getJSONObject("payload")
        assertEquals("ws1", readPayload.getString("workspaceId"))
        assertEquals("s1", readPayload.getString("sessionId"))
        assertEquals(12345L, readPayload.getLong("lastReadAt"))
        assertEquals("m9", readPayload.getString("seenFailedUserMsgId"))

        val readOnlyAtJson = JSONObject(
            encodeRustRuntimeCommand(scope, RuntimeCommand.MarkRead("s2", lastReadAt = 54321L)),
        )
        val readOnlyAtPayload = readOnlyAtJson.getJSONObject("command").getJSONObject("payload")
        assertEquals("s2", readOnlyAtPayload.getString("sessionId"))
        assertEquals(54321L, readOnlyAtPayload.getLong("lastReadAt"))
        assertFalse(readOnlyAtPayload.has("seenFailedUserMsgId"))

        val unreadJson = JSONObject(
            encodeRustRuntimeCommand(scope, RuntimeCommand.MarkUnread("s3")),
        )
        val unreadCmd = unreadJson.getJSONObject("command")
        assertEquals("extended", unreadCmd.getString("domain"))
        assertEquals("runtime", unreadCmd.getString("namespace"))
        assertEquals("markSessionUnread", unreadCmd.getString("action"))
        assertEquals("ws1", unreadCmd.getJSONObject("payload").getString("workspaceId"))
        assertEquals("s3", unreadCmd.getJSONObject("payload").getString("sessionId"))
        assertTrue(readJson.getInt("schemaVersion") >= 1)
    }
}
