package app.lody.android.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.ColorRes
import app.lody.android.R
import app.lody.android.home.HomeActivity

internal const val LIVE_ACTIVITY_CHANNEL_ID = "lody_live_activity"
internal const val LIVE_ACTIVITY_NOTIFICATION_TAG = "lody_live_activity"
internal const val LIVE_ACTIVITY_NOTIFICATION_GROUP = "lody_live_activity_group"
internal const val LIVE_ACTIVITY_NOTIFICATION_ID = 0x4C4F4459

private const val REQUEST_CODE_OPEN_BASE = 0x4C10
private const val REQUEST_CODE_DISMISS = 0x4C04

internal interface LiveActivityPresenter {
    fun areNotificationsEnabled(): Boolean
    fun show(state: ConversationActivityPolicy.LiveActivityState, userId: String)
    fun cancel()
}

/**
 * Ensures the silent Live Activity notification channel exists (`IMPORTANCE_DEFAULT` with sound
 * and vibration disabled so updates stay visible on the Lock Screen without ringing or buzzing).
 */
internal fun ensureLiveActivityChannel(context: Context) {
    val manager = context.getSystemService(NotificationManager::class.java)
    val channel = NotificationChannel(
        LIVE_ACTIVITY_CHANNEL_ID,
        context.getString(R.string.live_activity_channel_name),
        NotificationManager.IMPORTANCE_DEFAULT,
    ).apply {
        description = context.getString(R.string.live_activity_channel_description)
        setSound(null, null)
        enableVibration(false)
        setShowBadge(false)
        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
    }
    manager.createNotificationChannel(channel)
    clearOrphanedLiveActivityClone(manager)
}

/**
 * Removes any legacy untagged `(tag=null, id=LIVE_ACTIVITY_NOTIFICATION_ID)` notification
 * previously cloned by OneSignal's groupless handler, scoped strictly to our Live Activity channel.
 */
internal fun clearOrphanedLiveActivityClone(manager: NotificationManager) {
    val hasOrphan = try {
        manager.activeNotifications.any { sbn ->
            sbn.id == LIVE_ACTIVITY_NOTIFICATION_ID &&
                sbn.tag == null &&
                sbn.notification.channelId == LIVE_ACTIVITY_CHANNEL_ID
        }
    } catch (_: SecurityException) {
        false
    }
    if (hasOrphan) {
        manager.cancel(LIVE_ACTIVITY_NOTIFICATION_ID)
    }
}

internal fun isLiveActivityNotificationAuthorized(context: Context): Boolean {
    val manager = context.getSystemService(NotificationManager::class.java)
    if (!manager.areNotificationsEnabled()) return false
    val channel = manager.getNotificationChannel(LIVE_ACTIVITY_CHANNEL_ID)
    return channel == null || channel.importance != NotificationManager.IMPORTANCE_NONE
}

internal class SystemLiveActivityPresenter(private val context: Context) : LiveActivityPresenter {
    override fun areNotificationsEnabled(): Boolean = isLiveActivityNotificationAuthorized(context)

    override fun show(state: ConversationActivityPolicy.LiveActivityState, userId: String) {
        ensureLiveActivityChannel(context)
        val notification = buildLiveActivityNotification(context, state, userId)
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.notify(LIVE_ACTIVITY_NOTIFICATION_TAG, LIVE_ACTIVITY_NOTIFICATION_ID, notification)
    }

    override fun cancel() {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.cancel(LIVE_ACTIVITY_NOTIFICATION_TAG, LIVE_ACTIVITY_NOTIFICATION_ID)
        clearOrphanedLiveActivityClone(manager)
    }
}

internal fun formatCompactRelativeTime(updatedAtMs: Long, nowMs: Long): String {
    if (updatedAtMs <= 0L) return ""
    val elapsedMs = (nowMs - updatedAtMs).coerceAtLeast(0L)
    val minute = 60_000L
    val hour = 60L * minute
    val day = 24L * hour
    return when {
        elapsedMs < minute -> "now"
        elapsedMs < hour -> "${(elapsedMs / minute).coerceAtLeast(1L)}m"
        elapsedMs < day -> "${(elapsedMs / hour).coerceAtLeast(1L)}h"
        else -> "${(elapsedMs / day).coerceAtLeast(1L)}d"
    }
}

internal fun buildLiveActivityNotification(
    context: Context,
    state: ConversationActivityPolicy.LiveActivityState,
    userId: String,
    nowMs: Long = System.currentTimeMillis(),
): Notification {
    val isActive = state.lifecycle == ConversationActivityPolicy.ActivityLifecycle.ACTIVE ||
        state.lifecycle == ConversationActivityPolicy.ActivityLifecycle.STALE
    val visibleItems = state.items.take(ConversationActivityPolicy.MAX_VISIBLE_ITEMS)
    val featured = visibleItems.firstOrNull()

    val collapsed = buildCollapsedRemoteViews(context, state, visibleItems, userId, nowMs)
    val expanded = buildExpandedRemoteViews(context, state, visibleItems, userId, nowMs)

    val fallbackTitle = if (isActive) {
        formatCountsSummary(context, state)
    } else {
        context.getString(R.string.live_activity_completed_title, state.statusCounts.unread.coerceAtLeast(visibleItems.size))
    }
    val fallbackText = featured?.title?.ifBlank { state.workspaceName } ?: state.workspaceName

    val builder = Notification.Builder(context, LIVE_ACTIVITY_CHANNEL_ID)
        .setSmallIcon(R.drawable.lody_notification)
        .setContentTitle(fallbackTitle)
        .setContentText(fallbackText)
        .setGroup(LIVE_ACTIVITY_NOTIFICATION_GROUP)
        .setStyle(Notification.DecoratedCustomViewStyle())
        .setOnlyAlertOnce(true)
        .setShowWhen(true)
        .setWhen(state.updatedAt.takeIf { it > 0L } ?: nowMs)
        .setVisibility(Notification.VISIBILITY_PUBLIC)
        .setOngoing(isActive)
        .setAutoCancel(!isActive)
        .setCategory(if (isActive) Notification.CATEGORY_PROGRESS else Notification.CATEGORY_STATUS)
        .setContentIntent(buildOpenIntent(context, state, featured?.id, userId, REQUEST_CODE_OPEN_BASE))
        .setCustomContentView(collapsed)
        .setCustomBigContentView(expanded)
        .setCustomHeadsUpContentView(collapsed)

    if (!isActive) {
        val dismissIntent = Intent(context, LiveActivityDismissReceiver::class.java)
            .setAction(ACTION_LIVE_ACTIVITY_DISMISS)
            .putExtra(EXTRA_ACTIVITY_ID, state.activityId)
        builder.setDeleteIntent(
            PendingIntent.getBroadcast(
                context,
                REQUEST_CODE_DISMISS,
                dismissIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            ),
        )
    }

    return builder.build()
}

private fun buildCollapsedRemoteViews(
    context: Context,
    state: ConversationActivityPolicy.LiveActivityState,
    visibleItems: List<ConversationActivityPolicy.ActivityItem>,
    userId: String,
    nowMs: Long,
): RemoteViews {
    val views = RemoteViews(context.packageName, R.layout.notification_live_activity_collapsed)
    views.setTextViewText(R.id.live_activity_collapsed_summary, formatCountsSummary(context, state))

    val featured = visibleItems.firstOrNull()
    if (featured != null) {
        views.setViewVisibility(R.id.live_activity_collapsed_dot, View.VISIBLE)
        views.setViewVisibility(R.id.live_activity_collapsed_status, View.VISIBLE)
        views.setViewVisibility(R.id.live_activity_collapsed_row, View.VISIBLE)
        views.setImageViewResource(R.id.live_activity_collapsed_dot, statusDotDrawable(featured.status))
        views.setTextViewText(R.id.live_activity_collapsed_status, formatStatusLabel(context, featured.status))
        setRemoteTextColor(context, views, R.id.live_activity_collapsed_status, statusTextColorRes(featured.status))
        views.setImageViewBitmap(
            R.id.live_activity_collapsed_agent,
            renderAgentBadgeBitmap(context, featured.agentLogoKind, featured.agentLogoText),
        )
        views.setTextViewText(
            R.id.live_activity_collapsed_title,
            featured.title.ifBlank { context.getString(R.string.app_name) },
        )
        views.setTextViewText(
            R.id.live_activity_collapsed_time,
            formatCompactRelativeTime(featured.updatedAt, nowMs),
        )
        views.setOnClickPendingIntent(
            R.id.live_activity_collapsed_row,
            buildOpenIntent(context, state, featured.id, userId, REQUEST_CODE_OPEN_BASE),
        )
    } else {
        views.setViewVisibility(R.id.live_activity_collapsed_dot, View.GONE)
        views.setViewVisibility(R.id.live_activity_collapsed_status, View.GONE)
        views.setViewVisibility(R.id.live_activity_collapsed_row, View.GONE)
    }
    return views
}

private fun buildExpandedRemoteViews(
    context: Context,
    state: ConversationActivityPolicy.LiveActivityState,
    visibleItems: List<ConversationActivityPolicy.ActivityItem>,
    userId: String,
    nowMs: Long,
): RemoteViews {
    val views = RemoteViews(context.packageName, R.layout.notification_live_activity_expanded)
    views.setTextViewText(R.id.live_activity_expanded_summary, formatCountsSummary(context, state))
    views.removeAllViews(R.id.live_activity_rows)

    if (visibleItems.isEmpty()) {
        views.setViewVisibility(R.id.live_activity_rows, View.GONE)
    } else {
        views.setViewVisibility(R.id.live_activity_rows, View.VISIBLE)
        visibleItems.forEachIndexed { index, item ->
            val row = RemoteViews(context.packageName, R.layout.notification_live_activity_row)
            row.setImageViewResource(R.id.live_activity_row_dot, statusDotDrawable(item.status))
            row.setTextViewText(R.id.live_activity_row_status, formatStatusLabel(context, item.status))
            setRemoteTextColor(context, row, R.id.live_activity_row_status, statusTextColorRes(item.status))
            row.setImageViewBitmap(
                R.id.live_activity_row_agent,
                renderAgentBadgeBitmap(context, item.agentLogoKind, item.agentLogoText),
            )
            row.setTextViewText(
                R.id.live_activity_row_title,
                item.title.ifBlank { context.getString(R.string.app_name) },
            )
            row.setTextViewText(
                R.id.live_activity_row_time,
                formatCompactRelativeTime(item.updatedAt, nowMs),
            )
            row.setOnClickPendingIntent(
                R.id.live_activity_row_root,
                buildOpenIntent(context, state, item.id, userId, REQUEST_CODE_OPEN_BASE + index + 1),
            )
            views.addView(R.id.live_activity_rows, row)
        }
    }

    val extraCount = (state.totalCount - visibleItems.size).coerceAtLeast(0)
    if (extraCount > 0) {
        views.setViewVisibility(R.id.live_activity_more, View.VISIBLE)
        views.setTextViewText(R.id.live_activity_more, context.getString(R.string.live_activity_more_count, extraCount))
    } else {
        views.setViewVisibility(R.id.live_activity_more, View.GONE)
    }

    return views
}

private fun statusDotDrawable(status: ConversationActivityPolicy.ActivityStatus): Int = when (status) {
    ConversationActivityPolicy.ActivityStatus.PERMISSION -> R.drawable.bg_live_activity_dot_permission
    ConversationActivityPolicy.ActivityStatus.QUESTION -> R.drawable.bg_live_activity_dot_question
    ConversationActivityPolicy.ActivityStatus.RUNNING -> R.drawable.bg_live_activity_dot_running
    ConversationActivityPolicy.ActivityStatus.UNREAD -> R.drawable.bg_live_activity_dot_unread
}

private fun setRemoteTextColor(
    context: Context,
    views: RemoteViews,
    viewId: Int,
    @ColorRes colorResId: Int,
) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        views.setColor(viewId, "setTextColor", colorResId)
    } else {
        views.setTextColor(viewId, context.getColor(colorResId))
    }
}

@ColorRes
private fun statusTextColorRes(status: ConversationActivityPolicy.ActivityStatus): Int = when (status) {
    ConversationActivityPolicy.ActivityStatus.PERMISSION -> R.color.live_activity_status_permission
    ConversationActivityPolicy.ActivityStatus.QUESTION -> R.color.live_activity_status_question
    ConversationActivityPolicy.ActivityStatus.RUNNING -> R.color.live_activity_status_running
    ConversationActivityPolicy.ActivityStatus.UNREAD -> R.color.live_activity_status_unread
}

private fun buildOpenIntent(
    context: Context,
    state: ConversationActivityPolicy.LiveActivityState,
    sessionId: String?,
    userId: String,
    requestCode: Int,
): PendingIntent {
    val intent = if (!sessionId.isNullOrBlank() && state.workspaceSlug.isNotBlank()) {
        Intent(context, HomeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("route", "/${state.workspaceSlug}/sessions/$sessionId")
            .putExtra("recipientUserId", userId)
    } else if (!sessionId.isNullOrBlank()) {
        val deepLink = Uri.Builder()
            .scheme("lody")
            .authority("session")
            .appendPath(sessionId)
            .appendQueryParameter("workspace", state.workspaceId)
            .build()
        Intent(Intent.ACTION_VIEW, deepLink, context, HomeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    } else {
        Intent(context, HomeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
    return PendingIntent.getActivity(
        context,
        requestCode,
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}

private fun formatStatusLabel(context: Context, status: ConversationActivityPolicy.ActivityStatus): String =
    when (status) {
        ConversationActivityPolicy.ActivityStatus.PERMISSION -> context.getString(R.string.live_activity_status_permission)
        ConversationActivityPolicy.ActivityStatus.QUESTION -> context.getString(R.string.live_activity_status_question)
        ConversationActivityPolicy.ActivityStatus.RUNNING -> context.getString(R.string.live_activity_status_running)
        ConversationActivityPolicy.ActivityStatus.UNREAD -> context.getString(R.string.live_activity_status_unread)
    }

private fun formatCountsSummary(
    context: Context,
    state: ConversationActivityPolicy.LiveActivityState,
): String {
    val counts = state.statusCounts
    val parts = ArrayList<String>(4)
    if (counts.permission > 0) parts.add(context.getString(R.string.live_activity_summary_permission, counts.permission))
    if (counts.question > 0) parts.add(context.getString(R.string.live_activity_summary_question, counts.question))
    if (counts.running > 0) parts.add(context.getString(R.string.live_activity_summary_running, counts.running))
    if (counts.unread > 0) parts.add(context.getString(R.string.live_activity_summary_unread, counts.unread))
    return if (parts.isEmpty()) context.getString(R.string.app_name) else parts.joinToString(" · ")
}
