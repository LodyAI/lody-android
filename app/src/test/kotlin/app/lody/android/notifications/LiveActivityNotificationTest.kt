package app.lody.android.notifications

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import app.lody.android.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class LiveActivityNotificationTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun sampleActiveState(
        permission: Boolean = true,
    ) = ConversationActivityPolicy.LiveActivityState(
        activityId = ConversationActivityPolicy.expectedActivityId("ws-1", "user-1"),
        workspaceId = "ws-1",
        workspaceName = "Team",
        workspaceSlug = "team",
        lifecycle = ConversationActivityPolicy.ActivityLifecycle.ACTIVE,
        totalCount = 2,
        statusCounts = if (permission) {
            ConversationActivityPolicy.StatusCounts(permission = 1, running = 1)
        } else {
            ConversationActivityPolicy.StatusCounts(running = 2)
        },
        items = listOf(
            ConversationActivityPolicy.ActivityItem(
                id = "s-1",
                status = if (permission) ConversationActivityPolicy.ActivityStatus.PERMISSION else ConversationActivityPolicy.ActivityStatus.RUNNING,
                title = "Deploy build",
                agentLogoKind = "antigravity",
                agentLogoText = "AN",
                updatedAt = 100_000L,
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
    fun `active permission notification uses DecoratedCustomViewStyle, isolated group, and adaptive RemoteViews`() {
        val state = sampleActiveState(permission = true)

        val notification = buildLiveActivityNotification(context, state, "user-1", nowMs = 110_000L)
        assertTrue((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0)
        assertTrue((notification.flags and Notification.FLAG_ONLY_ALERT_ONCE) != 0)
        assertEquals(LIVE_ACTIVITY_NOTIFICATION_GROUP, notification.group)
        assertNotEquals("os_group_undefined", notification.group)
        assertEquals(
            Notification.DecoratedCustomViewStyle::class.java.name,
            notification.extras.getString(Notification.EXTRA_TEMPLATE),
        )
        assertNotNull(notification.contentView)
        assertNotNull(notification.bigContentView)

        val collapsed = notification.contentView!!.apply(context, FrameLayout(context))
        assertEquals(View.VISIBLE, collapsed.findViewById<View>(R.id.live_activity_collapsed_dot).visibility)
        assertEquals("Permission", collapsed.findViewById<TextView>(R.id.live_activity_collapsed_status).text.toString())
        assertEquals("1 permission · 1 running", collapsed.findViewById<TextView>(R.id.live_activity_collapsed_summary).text.toString())
        assertEquals("Deploy build", collapsed.findViewById<TextView>(R.id.live_activity_collapsed_title).text.toString())
        assertEquals("now", collapsed.findViewById<TextView>(R.id.live_activity_collapsed_time).text.toString())

        val expanded = notification.bigContentView!!.apply(context, FrameLayout(context))
        assertEquals("1 permission · 1 running", expanded.findViewById<TextView>(R.id.live_activity_expanded_summary).text.toString())
        val rows = expanded.findViewById<LinearLayout>(R.id.live_activity_rows)
        assertEquals(2, rows.childCount)
        assertEquals("Permission", rows.getChildAt(0).findViewById<TextView>(R.id.live_activity_row_status).text.toString())
        assertEquals("Deploy build", rows.getChildAt(0).findViewById<TextView>(R.id.live_activity_row_title).text.toString())
        assertEquals("Running", rows.getChildAt(1).findViewById<TextView>(R.id.live_activity_row_status).text.toString())
        assertEquals("Run tests", rows.getChildAt(1).findViewById<TextView>(R.id.live_activity_row_title).text.toString())

        // Tapping the notification opens the pending-approval conversation in-app (no lock-screen actions).
        assertNull(notification.actions)
        val contentIntent = shadowOf(notification.contentIntent).savedIntent
        assertEquals("/team/sessions/s-1", contentIntent.getStringExtra("route"))
        assertEquals("user-1", contentIntent.getStringExtra("recipientUserId"))
    }

    @Test
    fun `channel setup and presenter clear orphaned untagged Live Activity clone without touching other channels`() {
        val manager = context.getSystemService(NotificationManager::class.java)
        val shadowManager = shadowOf(manager)
        ensureLiveActivityChannel(context)

        // Simulate a stale untagged clone previously re-posted by OneSignal's groupless handler
        // alongside an unrelated notification on the standard "lody" channel.
        val orphan = Notification.Builder(context, LIVE_ACTIVITY_CHANNEL_ID)
            .setSmallIcon(R.drawable.lody_notification)
            .setGroup("os_group_undefined")
            .build()
        val regular = Notification.Builder(context, "lody")
            .setSmallIcon(R.drawable.lody_notification)
            .build()
        manager.notify(LIVE_ACTIVITY_NOTIFICATION_ID, orphan)
        manager.notify(999, regular)
        assertEquals(2, shadowManager.allNotifications.size)

        // Startup channel setup cleans up an orphan even when no active session exists yet.
        ensureLiveActivityChannel(context)
        assertNull(shadowManager.getNotification(null, LIVE_ACTIVITY_NOTIFICATION_ID))
        assertNotNull(shadowManager.getNotification(null, 999))

        // Showing and cancelling also clear any untagged Live Activity clone without affecting unrelated alerts.
        manager.notify(LIVE_ACTIVITY_NOTIFICATION_ID, orphan)
        val presenter = SystemLiveActivityPresenter(context)
        presenter.show(sampleActiveState(permission = false), "user-1")

        assertNull(shadowManager.getNotification(null, LIVE_ACTIVITY_NOTIFICATION_ID))
        val active = shadowManager.getNotification(LIVE_ACTIVITY_NOTIFICATION_TAG, LIVE_ACTIVITY_NOTIFICATION_ID)
        assertNotNull(active)
        assertEquals(LIVE_ACTIVITY_NOTIFICATION_GROUP, active!!.group)
        assertEquals(2, shadowManager.allNotifications.size)

        manager.notify(LIVE_ACTIVITY_NOTIFICATION_ID, orphan)
        assertEquals(3, shadowManager.allNotifications.size)
        presenter.cancel()
        assertNull(shadowManager.getNotification(LIVE_ACTIVITY_NOTIFICATION_TAG, LIVE_ACTIVITY_NOTIFICATION_ID))
        assertNull(shadowManager.getNotification(null, LIVE_ACTIVITY_NOTIFICATION_ID))
        assertNotNull(shadowManager.getNotification(null, 999))
        assertEquals(1, shadowManager.allNotifications.size)
    }

    @Test
    fun `collapsed and expanded layouts adapt text colors across light and night UI modes`() {
        val state = sampleActiveState(permission = true)
        val notification = buildLiveActivityNotification(context, state, "user-1", nowMs = 110_000L)

        val lightConfig = Configuration(context.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_NO
        }
        val nightConfig = Configuration(context.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
        }
        val lightContext = context.createConfigurationContext(lightConfig)
        val nightContext = context.createConfigurationContext(nightConfig)

        val lightCollapsed = notification.contentView!!.apply(lightContext, FrameLayout(lightContext))
        val nightCollapsed = notification.contentView!!.apply(nightContext, FrameLayout(nightContext))

        val lightTitleColor = lightCollapsed.findViewById<TextView>(R.id.live_activity_collapsed_title).currentTextColor
        val nightTitleColor = nightCollapsed.findViewById<TextView>(R.id.live_activity_collapsed_title).currentTextColor
        assertEquals(lightContext.getColor(R.color.live_activity_text_primary), lightTitleColor)
        assertEquals(nightContext.getColor(R.color.live_activity_text_primary), nightTitleColor)
        assertNotEquals(lightTitleColor, nightTitleColor)

        val lightStatusColor = lightCollapsed.findViewById<TextView>(R.id.live_activity_collapsed_status).currentTextColor
        val nightStatusColor = nightCollapsed.findViewById<TextView>(R.id.live_activity_collapsed_status).currentTextColor
        assertEquals(lightContext.getColor(R.color.live_activity_status_permission), lightStatusColor)
        assertEquals(nightContext.getColor(R.color.live_activity_status_permission), nightStatusColor)
        assertNotEquals(lightStatusColor, nightStatusColor)

        val lightExpanded = notification.bigContentView!!.apply(lightContext, FrameLayout(lightContext))
        val nightExpanded = notification.bigContentView!!.apply(nightContext, FrameLayout(nightContext))

        val lightPermRow = lightExpanded.findViewById<LinearLayout>(R.id.live_activity_rows).getChildAt(0)
        val nightPermRow = nightExpanded.findViewById<LinearLayout>(R.id.live_activity_rows).getChildAt(0)
        val lightPermStatus = lightPermRow.findViewById<TextView>(R.id.live_activity_row_status).currentTextColor
        val nightPermStatus = nightPermRow.findViewById<TextView>(R.id.live_activity_row_status).currentTextColor
        assertEquals(lightContext.getColor(R.color.live_activity_status_permission), lightPermStatus)
        assertEquals(nightContext.getColor(R.color.live_activity_status_permission), nightPermStatus)
        assertNotEquals(lightPermStatus, nightPermStatus)

        val lightRow = lightExpanded.findViewById<LinearLayout>(R.id.live_activity_rows).getChildAt(1)
        val nightRow = nightExpanded.findViewById<LinearLayout>(R.id.live_activity_rows).getChildAt(1)
        val lightRowStatus = lightRow.findViewById<TextView>(R.id.live_activity_row_status).currentTextColor
        val nightRowStatus = nightRow.findViewById<TextView>(R.id.live_activity_row_status).currentTextColor
        assertEquals(lightContext.getColor(R.color.live_activity_status_running), lightRowStatus)
        assertEquals(nightContext.getColor(R.color.live_activity_status_running), nightRowStatus)
        assertNotEquals(lightRowStatus, nightRowStatus)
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
        val rows = expanded.findViewById<LinearLayout>(R.id.live_activity_rows)
        assertEquals(2, rows.childCount)
        assertEquals("now", rows.getChildAt(0).findViewById<TextView>(R.id.live_activity_row_time).text.toString())
        assertEquals("6m", rows.getChildAt(1).findViewById<TextView>(R.id.live_activity_row_time).text.toString())
    }

    @Test
    fun `compact relative time and agent badge bitmap cover all buckets and stay opaque on light surfaces`() {
        assertEquals("now", formatCompactRelativeTime(100_000L, 120_000L))
        assertEquals("6m", formatCompactRelativeTime(100_000L, 460_000L))
        assertEquals("2h", formatCompactRelativeTime(0L + 1_000L, 7_201_000L))
        assertEquals("3d", formatCompactRelativeTime(1_000L, 3 * 86_400_000L + 1_000L))

        val badge = renderAgentBadgeBitmap(context, "antigravity", "AN")
        assertTrue(badge.width > 0 && badge.height > 0)
        val fallback = renderAgentBadgeBitmap(context, "custom-agent", "CA")
        assertTrue(fallback.width > 0 && fallback.height > 0)

        for (kind in listOf("codex", "claude", "deepseek", "mimo", "minimax", "antigravity", "kimi", "gemini", "cursor", "custom-agent")) {
            assertEquals(
                "Agent badge background for $kind must be opaque for light notification surfaces",
                255,
                Color.alpha(agentBadgeBackgroundColor(kind)),
            )
        }
    }
}
