package app.lody.android.notifications

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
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
    fun `active permission notification is ongoing, standard template, and exposes Allow and Reject actions`() {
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
                    permissionRequestId = "req-1",
                    permissionCommand = "pnpm release",
                ),
                ConversationActivityPolicy.ActivityItem(
                    id = "s-2",
                    status = ConversationActivityPolicy.ActivityStatus.RUNNING,
                    title = "Run tests",
                ),
            ),
            updatedAt = 100_000L,
            staleAtMs = 500_000L,
        )

        val notification = buildLiveActivityNotification(context, state, "user-1")
        assertTrue((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0)
        assertTrue((notification.flags and Notification.FLAG_ONLY_ALERT_ONCE) != 0)
        assertEquals(2, notification.actions?.size)
        assertEquals("Allow", notification.actions[0].title.toString())
        assertEquals("Reject", notification.actions[1].title.toString())
        assertTrue(formatLiveActivityChipText(context, state).length <= 7)

        // While SENDING, actions are hidden to prevent duplicate submissions
        val sendingState = state.copy(
            items = listOf(state.items[0].copy(permissionResponseState = ConversationActivityPolicy.PermissionResponseState.SENDING)),
        )
        val sendingNotification = buildLiveActivityNotification(context, sendingState, "user-1")
        assertTrue(sendingNotification.actions.isNullOrEmpty())
    }

    @Test
    fun `ended completed summary notification is swipeable and attaches deleteIntent`() {
        val state = ConversationActivityPolicy.LiveActivityState(
            activityId = ConversationActivityPolicy.expectedActivityId("ws-1", "user-1"),
            workspaceId = "ws-1",
            workspaceName = "Team",
            workspaceSlug = "team",
            lifecycle = ConversationActivityPolicy.ActivityLifecycle.ENDED,
            totalCount = 2,
            statusCounts = ConversationActivityPolicy.StatusCounts(unread = 2),
            items = listOf(
                ConversationActivityPolicy.ActivityItem("s-1", ConversationActivityPolicy.ActivityStatus.UNREAD, "Fix bug"),
                ConversationActivityPolicy.ActivityItem("s-2", ConversationActivityPolicy.ActivityStatus.UNREAD, "Write docs"),
            ),
            updatedAt = 200_000L,
            staleAtMs = 0L,
        )

        val notification = buildLiveActivityNotification(context, state, "user-1")
        assertEquals(0, notification.flags and Notification.FLAG_ONGOING_EVENT)
        assertTrue((notification.flags and Notification.FLAG_AUTO_CANCEL) != 0)
        assertNotNull(notification.deleteIntent)
    }
}
