package app.lody.android.notifications

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import app.lody.android.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class LiveActivityNotificationTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `live activity channel uses DEFAULT importance with silent sound and vibration`() {
        ensureLiveActivityChannel(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = manager.getNotificationChannel(LIVE_ACTIVITY_CHANNEL_ID)
        assertNotNull(channel)
        assertEquals(NotificationManager.IMPORTANCE_DEFAULT, channel!!.importance)
        assertNull(channel.sound)
        assertFalse(channel.shouldVibrate())
    }

    @Test
    fun `active permission notification renders iOS-style custom RemoteViews card with Allow and Reject buttons`() {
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
                    title = "Deploy build",
                    agentLogoKind = "antigravity",
                    agentLogoText = "AN",
                    updatedAt = 100_000L,
                    permissionRequestId = "req-1",
                    permissionCommand = "pnpm release",
                ),
                ConversationActivityPolicy.ActivityItem(
                    id = "s-2",
                    status = ConversationActivityPolicy.ActivityStatus.RUNNING,
                    title = "Run tests",
                    agentLogoKind = "codex",
                    agentLogoText = "CX",
                    updatedAt = 90_000L,
                ),
            ),
            updatedAt = 100_000L,
            staleAtMs = 500_000L,
        )

        val notification = buildLiveActivityNotification(context, state, "user-1", nowMs = 110_000L)
        assertTrue((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0)
        assertTrue((notification.flags and Notification.FLAG_ONLY_ALERT_ONCE) != 0)
        assertNotNull(notification.contentView)
        assertNotNull(notification.bigContentView)

        val expanded = notification.bigContentView!!.apply(context, FrameLayout(context))
        assertEquals(View.VISIBLE, expanded.findViewById<View>(R.id.live_activity_permission_card).visibility)
        assertEquals("Deploy build", expanded.findViewById<TextView>(R.id.live_activity_permission_title).text.toString())
        assertEquals("pnpm release", expanded.findViewById<TextView>(R.id.live_activity_permission_cmd).text.toString())
        assertEquals(View.VISIBLE, expanded.findViewById<View>(R.id.live_activity_permission_actions).visibility)
        assertTrue(expanded.findViewById<TextView>(R.id.live_activity_btn_allow).text.toString().contains("Allow"))
        assertTrue(expanded.findViewById<TextView>(R.id.live_activity_btn_reject).text.toString().contains("Reject"))
        assertEquals(1, expanded.findViewById<LinearLayout>(R.id.live_activity_rows).childCount)

        // While SENDING, inline action buttons hide and feedback capsule appears
        val sendingState = state.copy(
            items = listOf(
                state.items[0].copy(permissionResponseState = ConversationActivityPolicy.PermissionResponseState.SENDING),
                state.items[1],
            ),
        )
        val sendingExpanded = buildLiveActivityNotification(context, sendingState, "user-1", nowMs = 115_000L)
            .bigContentView!!.apply(context, FrameLayout(context))
        assertEquals(View.GONE, sendingExpanded.findViewById<View>(R.id.live_activity_permission_actions).visibility)
        assertEquals(View.VISIBLE, sendingExpanded.findViewById<View>(R.id.live_activity_permission_feedback).visibility)
        assertEquals("Sending…", sendingExpanded.findViewById<TextView>(R.id.live_activity_permission_feedback).text.toString())
    }

    @Test
    fun `ended completed summary renders all conversation rows with compact relative timestamps and deleteIntent`() {
        val nowMs = 600_000L
        val state = ConversationActivityPolicy.LiveActivityState(
            activityId = ConversationActivityPolicy.expectedActivityId("ws-1", "user-1"),
            workspaceId = "ws-1",
            workspaceName = "Team",
            workspaceSlug = "team",
            lifecycle = ConversationActivityPolicy.ActivityLifecycle.ENDED,
            totalCount = 2,
            statusCounts = ConversationActivityPolicy.StatusCounts(unread = 2),
            items = listOf(
                ConversationActivityPolicy.ActivityItem("s-1", ConversationActivityPolicy.ActivityStatus.UNREAD, "Switch Nightly and Release", "antigravity", "AN", updatedAt = nowMs - 10_000L),
                ConversationActivityPolicy.ActivityItem("s-2", ConversationActivityPolicy.ActivityStatus.UNREAD, "Research Android Live Activity", "claude", "CC", updatedAt = nowMs - 360_000L),
            ),
            updatedAt = nowMs,
            staleAtMs = 0L,
        )

        val notification = buildLiveActivityNotification(context, state, "user-1", nowMs = nowMs)
        assertEquals(0, notification.flags and Notification.FLAG_ONGOING_EVENT)
        assertTrue((notification.flags and Notification.FLAG_AUTO_CANCEL) != 0)
        assertNotNull(notification.deleteIntent)

        val expanded = notification.bigContentView!!.apply(context, FrameLayout(context))
        assertEquals(View.GONE, expanded.findViewById<View>(R.id.live_activity_permission_card).visibility)
        val rows = expanded.findViewById<LinearLayout>(R.id.live_activity_rows)
        assertEquals(2, rows.childCount)
        assertEquals("now", rows.getChildAt(0).findViewById<TextView>(R.id.live_activity_row_time).text.toString())
        assertEquals("6m", rows.getChildAt(1).findViewById<TextView>(R.id.live_activity_row_time).text.toString())
    }

    @Test
    fun `compact relative time and agent badge bitmap cover all buckets and brands`() {
        assertEquals("now", formatCompactRelativeTime(100_000L, 120_000L))
        assertEquals("6m", formatCompactRelativeTime(100_000L, 460_000L))
        assertEquals("2h", formatCompactRelativeTime(0L + 1_000L, 7_201_000L))
        assertEquals("3d", formatCompactRelativeTime(1_000L, 3 * 86_400_000L + 1_000L))

        val badge = renderAgentBadgeBitmap(context, "antigravity", "AN")
        assertTrue(badge.width > 0 && badge.height > 0)
        val fallback = renderAgentBadgeBitmap(context, "custom-agent", "CA")
        assertTrue(fallback.width > 0 && fallback.height > 0)
    }
}
