package app.lody.android.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import app.lody.android.R
import app.lody.android.home.HomeActivity

internal const val LIVE_ACTIVITY_CHANNEL_ID = "lody_live_activity"
internal const val LIVE_ACTIVITY_NOTIFICATION_TAG = "lody_live_activity"
internal const val LIVE_ACTIVITY_NOTIFICATION_ID = 0x4C4F4459

private const val REQUEST_CODE_OPEN = 0x4C01
private const val REQUEST_CODE_ALLOW = 0x4C02
private const val REQUEST_CODE_REJECT = 0x4C03
private const val REQUEST_CODE_DISMISS = 0x4C04
// Android 16.0 (API 36.0) reads this extra directly; the Builder setter arrived in API 36.1.
private const val EXTRA_REQUEST_PROMOTED_ONGOING_COMPAT = "android.requestPromotedOngoing"

internal interface LiveActivityPresenter {
    fun areNotificationsEnabled(): Boolean
    fun show(state: ConversationActivityPolicy.LiveActivityState, userId: String)
    fun cancel()
}

/**
 * Ensures the silent Live Updates notification channel exists.
 * Android 16 Promoted Ongoing notifications require `IMPORTANCE_DEFAULT` or higher;
 * clearing sound and vibration keeps every refresh silent while preserving promotion eligibility.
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
}

internal fun isLiveActivityNotificationAuthorized(context: Context): Boolean {
    val manager = context.getSystemService(NotificationManager::class.java)
    if (!manager.areNotificationsEnabled()) return false
    val channel = manager.getNotificationChannel(LIVE_ACTIVITY_CHANNEL_ID)
    return channel == null || channel.importance != NotificationManager.IMPORTANCE_NONE
}

internal fun canPostPromotedLiveUpdates(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA) return false
    return context.getSystemService(NotificationManager::class.java).canPostPromotedNotifications()
}

internal class SystemLiveActivityPresenter(private val context: Context) : LiveActivityPresenter {
    override fun areNotificationsEnabled(): Boolean = isLiveActivityNotificationAuthorized(context)

    override fun show(state: ConversationActivityPolicy.LiveActivityState, userId: String) {
        ensureLiveActivityChannel(context)
        val notification = buildLiveActivityNotification(context, state, userId)
        context.getSystemService(NotificationManager::class.java)
            .notify(LIVE_ACTIVITY_NOTIFICATION_TAG, LIVE_ACTIVITY_NOTIFICATION_ID, notification)
    }

    override fun cancel() {
        context.getSystemService(NotificationManager::class.java)
            .cancel(LIVE_ACTIVITY_NOTIFICATION_TAG, LIVE_ACTIVITY_NOTIFICATION_ID)
    }
}

internal fun formatLiveActivityChipText(
    context: Context,
    state: ConversationActivityPolicy.LiveActivityState,
): String {
    val counts = state.statusCounts
    val waiting = counts.permission + counts.question
    val raw = when {
        counts.permission > 0 -> context.getString(R.string.live_activity_chip_permission, counts.permission)
        waiting > 0 -> context.getString(R.string.live_activity_chip_question, waiting)
        counts.running > 0 -> context.getString(R.string.live_activity_chip_running, counts.running)
        counts.unread > 0 -> context.getString(R.string.live_activity_chip_unread, counts.unread)
        else -> context.getString(R.string.app_name)
    }
    return raw.trim().take(7)
}

internal fun buildLiveActivityNotification(
    context: Context,
    state: ConversationActivityPolicy.LiveActivityState,
    userId: String,
): Notification {
    val isActive = state.lifecycle == ConversationActivityPolicy.ActivityLifecycle.ACTIVE ||
        state.lifecycle == ConversationActivityPolicy.ActivityLifecycle.STALE
    val visibleItems = state.items.take(ConversationActivityPolicy.MAX_VISIBLE_ITEMS)
    val featured = visibleItems.firstOrNull()
    val permissionItem = visibleItems.firstOrNull { it.status == ConversationActivityPolicy.ActivityStatus.PERMISSION }

    val builder = Notification.Builder(context, LIVE_ACTIVITY_CHANNEL_ID)
        .setSmallIcon(R.drawable.lody_notification)
        .setOnlyAlertOnce(true)
        .setShowWhen(true)
        .setWhen(state.updatedAt.takeIf { it > 0L } ?: System.currentTimeMillis())
        .setVisibility(Notification.VISIBILITY_PUBLIC)
        .setColorized(false)
        .setOngoing(isActive)
        .setAutoCancel(!isActive)
        .setCategory(if (isActive) Notification.CATEGORY_PROGRESS else Notification.CATEGORY_STATUS)
        .setContentIntent(buildOpenIntent(context, state, featured?.id, userId))

    if (isActive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
        if (Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1) {
            builder.setRequestPromotedOngoing(true)
        } else {
            builder.addExtras(Bundle().apply { putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING_COMPAT, true) })
        }
        builder.setShortCriticalText(formatLiveActivityChipText(context, state))
    }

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

    val extraCount = (state.totalCount - visibleItems.size).coerceAtLeast(0)
    val summaryText = when {
        extraCount > 0 -> context.getString(R.string.live_activity_more_count, extraCount)
        state.workspaceName.isNotBlank() -> state.workspaceName
        else -> null
    }

    if (isActive && permissionItem != null) {
        val title = permissionItem.title.ifBlank { context.getString(R.string.live_activity_status_permission) }
        val responseLabel = permissionItem.permissionResponseState?.let { formatPermissionState(context, it) }
        val headline = context.getString(R.string.live_activity_permission_title, title)
        val primaryLine = when {
            responseLabel != null -> responseLabel
            !permissionItem.permissionCommand.isNullOrBlank() -> permissionItem.permissionCommand
            else -> formatCountsSummary(context, state)
        }
        builder.setContentTitle(headline)
        builder.setContentText(primaryLine)

        val detailLines = ArrayList<String>()
        if (!permissionItem.permissionCommand.isNullOrBlank()) {
            detailLines.add(permissionItem.permissionCommand)
        }
        if (responseLabel != null) {
            detailLines.add(responseLabel)
        }
        visibleItems.filter { it.id != permissionItem.id }.forEach { item ->
            detailLines.add(formatRowLine(context, item))
        }
        if (extraCount > 0) {
            detailLines.add(context.getString(R.string.live_activity_more_count, extraCount))
        }
        if (detailLines.isNotEmpty()) {
            val style = Notification.BigTextStyle()
                .setBigContentTitle(headline)
                .bigText(detailLines.joinToString("\n"))
            if (summaryText != null) style.setSummaryText(summaryText)
            builder.setStyle(style)
        }

        val requestId = permissionItem.permissionRequestId
        val canAct = requestId != null && (
            permissionItem.permissionResponseState == null ||
                permissionItem.permissionResponseState == ConversationActivityPolicy.PermissionResponseState.FAILED ||
                permissionItem.permissionResponseState == ConversationActivityPolicy.PermissionResponseState.TIMED_OUT
            )
        if (canAct) {
            builder.addAction(
                buildPermissionAction(
                    context = context,
                    label = context.getString(R.string.live_activity_action_allow),
                    requestCode = REQUEST_CODE_ALLOW,
                    activityId = state.activityId,
                    workspaceId = state.workspaceId,
                    sessionId = permissionItem.id,
                    requestId = requestId,
                    action = "allow",
                    recipientUserId = userId,
                ),
            )
            builder.addAction(
                buildPermissionAction(
                    context = context,
                    label = context.getString(R.string.live_activity_action_reject),
                    requestCode = REQUEST_CODE_REJECT,
                    activityId = state.activityId,
                    workspaceId = state.workspaceId,
                    sessionId = permissionItem.id,
                    requestId = requestId,
                    action = "reject",
                    recipientUserId = userId,
                ),
            )
        }
    } else if (visibleItems.size == 1 && featured != null) {
        val title = featured.title.ifBlank { context.getString(R.string.app_name) }
        val statusLabel = formatStatusLabel(context, featured.status)
        val contentText = if (state.workspaceName.isNotBlank()) "$statusLabel · ${state.workspaceName}" else statusLabel
        builder.setContentTitle(title)
        builder.setContentText(contentText)
        val style = Notification.BigTextStyle()
            .setBigContentTitle(title)
            .bigText(contentText)
        if (summaryText != null) style.setSummaryText(summaryText)
        builder.setStyle(style)
    } else {
        val title = if (isActive) {
            formatCountsSummary(context, state)
        } else {
            context.getString(R.string.live_activity_completed_title, state.statusCounts.unread.coerceAtLeast(visibleItems.size))
        }
        val contentText = featured?.let { formatRowLine(context, it) } ?: state.workspaceName
        builder.setContentTitle(title)
        builder.setContentText(contentText)
        val style = Notification.InboxStyle().setBigContentTitle(title)
        visibleItems.forEach { item -> style.addLine(formatRowLine(context, item)) }
        if (summaryText != null) style.setSummaryText(summaryText)
        builder.setStyle(style)
    }

    return builder.build()
}

private fun buildOpenIntent(
    context: Context,
    state: ConversationActivityPolicy.LiveActivityState,
    sessionId: String?,
    userId: String,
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
        REQUEST_CODE_OPEN,
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}

private fun buildPermissionAction(
    context: Context,
    label: String,
    requestCode: Int,
    activityId: String,
    workspaceId: String,
    sessionId: String,
    requestId: String,
    action: String,
    recipientUserId: String,
): Notification.Action {
    val intent = Intent(context, LiveActivityPermissionReceiver::class.java)
        .setAction(ACTION_LIVE_ACTIVITY_PERMISSION)
        .putExtra(EXTRA_ACTIVITY_ID, activityId)
        .putExtra(EXTRA_WORKSPACE_ID, workspaceId)
        .putExtra(EXTRA_SESSION_ID, sessionId)
        .putExtra(EXTRA_REQUEST_ID, requestId)
        .putExtra(EXTRA_ACTION, action)
        .putExtra(EXTRA_RECIPIENT_USER_ID, recipientUserId)
    val pending = PendingIntent.getBroadcast(
        context,
        requestCode,
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    return Notification.Action.Builder(null, label, pending).build()
}

private fun formatStatusLabel(context: Context, status: ConversationActivityPolicy.ActivityStatus): String =
    when (status) {
        ConversationActivityPolicy.ActivityStatus.PERMISSION -> context.getString(R.string.live_activity_status_permission)
        ConversationActivityPolicy.ActivityStatus.QUESTION -> context.getString(R.string.live_activity_status_question)
        ConversationActivityPolicy.ActivityStatus.RUNNING -> context.getString(R.string.live_activity_status_running)
        ConversationActivityPolicy.ActivityStatus.UNREAD -> context.getString(R.string.live_activity_status_unread)
    }

private fun formatPermissionState(context: Context, state: ConversationActivityPolicy.PermissionResponseState): String =
    when (state) {
        ConversationActivityPolicy.PermissionResponseState.SENDING -> context.getString(R.string.live_activity_permission_sending)
        ConversationActivityPolicy.PermissionResponseState.ALLOWED -> context.getString(R.string.live_activity_permission_allowed)
        ConversationActivityPolicy.PermissionResponseState.REJECTED -> context.getString(R.string.live_activity_permission_rejected)
        ConversationActivityPolicy.PermissionResponseState.FAILED -> context.getString(R.string.live_activity_permission_failed)
        ConversationActivityPolicy.PermissionResponseState.TIMED_OUT -> context.getString(R.string.live_activity_permission_timed_out)
    }

private fun formatRowLine(context: Context, item: ConversationActivityPolicy.ActivityItem): String {
    val label = item.permissionResponseState?.let { formatPermissionState(context, it) }
        ?: formatStatusLabel(context, item.status)
    val title = item.title.ifBlank { context.getString(R.string.app_name) }
    return "$label · $title"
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
