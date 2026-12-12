package app.lody.android.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.view.View
import android.widget.RemoteViews
import app.lody.android.R
import app.lody.android.home.HomeActivity

internal const val LIVE_ACTIVITY_CHANNEL_ID = "lody_live_activity"
internal const val LIVE_ACTIVITY_NOTIFICATION_TAG = "lody_live_activity"
internal const val LIVE_ACTIVITY_NOTIFICATION_ID = 0x4C4F4459

private const val REQUEST_CODE_OPEN_BASE = 0x4C10
private const val REQUEST_CODE_ALLOW = 0x4C02
private const val REQUEST_CODE_REJECT = 0x4C03
private const val REQUEST_CODE_DISMISS = 0x4C04

private const val COLOR_RUNNING = 0xFF45B3FF.toInt()
private const val COLOR_PERMISSION = 0xFFFFA321.toInt()
private const val COLOR_QUESTION = 0xFF80ADFF.toInt()
private const val COLOR_UNREAD = 0xFF3DD680.toInt()
private const val COLOR_FAILED = 0xFFFF6152.toInt()
private const val COLOR_REJECTED = 0xD6FFFFFF.toInt()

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
        context.getSystemService(NotificationManager::class.java)
            .notify(LIVE_ACTIVITY_NOTIFICATION_TAG, LIVE_ACTIVITY_NOTIFICATION_ID, notification)
    }

    override fun cancel() {
        context.getSystemService(NotificationManager::class.java)
            .cancel(LIVE_ACTIVITY_NOTIFICATION_TAG, LIVE_ACTIVITY_NOTIFICATION_ID)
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
    val permissionItem = if (isActive) {
        visibleItems.firstOrNull { it.status == ConversationActivityPolicy.ActivityStatus.PERMISSION && !it.permissionRequestId.isNullOrBlank() }
    } else {
        null
    }

    val collapsed = buildCollapsedRemoteViews(context, state, visibleItems, userId, nowMs)
    val expanded = buildExpandedRemoteViews(context, state, visibleItems, permissionItem, userId, nowMs)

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
        views.setViewVisibility(R.id.live_activity_collapsed_row, View.VISIBLE)
        views.setImageViewResource(R.id.live_activity_collapsed_dot, statusDotDrawable(featured.status))
        val statusLabel = featured.permissionResponseState?.let { formatPermissionState(context, it) }
            ?: formatStatusLabel(context, featured.status)
        views.setTextViewText(R.id.live_activity_collapsed_status, statusLabel)
        views.setTextColor(R.id.live_activity_collapsed_status, statusTextColor(featured))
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
        views.setViewVisibility(R.id.live_activity_collapsed_row, View.GONE)
    }
    return views
}

private fun buildExpandedRemoteViews(
    context: Context,
    state: ConversationActivityPolicy.LiveActivityState,
    visibleItems: List<ConversationActivityPolicy.ActivityItem>,
    permissionItem: ConversationActivityPolicy.ActivityItem?,
    userId: String,
    nowMs: Long,
): RemoteViews {
    val views = RemoteViews(context.packageName, R.layout.notification_live_activity_expanded)
    views.removeAllViews(R.id.live_activity_rows)

    if (permissionItem != null && !permissionItem.permissionRequestId.isNullOrBlank()) {
        views.setViewVisibility(R.id.live_activity_permission_card, View.VISIBLE)
        views.setImageViewBitmap(
            R.id.live_activity_permission_agent,
            renderAgentBadgeBitmap(context, permissionItem.agentLogoKind, permissionItem.agentLogoText),
        )
        views.setTextViewText(
            R.id.live_activity_permission_title,
            permissionItem.title.ifBlank { context.getString(R.string.live_activity_status_permission) },
        )

        val command = permissionItem.permissionCommand?.trim().orEmpty()
        if (command.isNotEmpty()) {
            views.setViewVisibility(R.id.live_activity_permission_cmd_row, View.VISIBLE)
            views.setTextViewText(R.id.live_activity_permission_cmd, command)
        } else {
            views.setViewVisibility(R.id.live_activity_permission_cmd_row, View.GONE)
        }

        val responseState = permissionItem.permissionResponseState
        val canAct = responseState == null ||
            responseState == ConversationActivityPolicy.PermissionResponseState.FAILED ||
            responseState == ConversationActivityPolicy.PermissionResponseState.TIMED_OUT
        if (canAct) {
            views.setViewVisibility(R.id.live_activity_permission_actions, View.VISIBLE)
            views.setTextViewText(
                R.id.live_activity_btn_reject,
                "✕  ${context.getString(R.string.live_activity_action_reject)}",
            )
            views.setTextViewText(
                R.id.live_activity_btn_allow,
                "✓  ${context.getString(R.string.live_activity_action_allow)}",
            )
            views.setOnClickPendingIntent(
                R.id.live_activity_btn_reject,
                buildPermissionPendingIntent(
                    context = context,
                    requestCode = REQUEST_CODE_REJECT,
                    activityId = state.activityId,
                    workspaceId = state.workspaceId,
                    sessionId = permissionItem.id,
                    requestId = permissionItem.permissionRequestId,
                    action = "reject",
                    recipientUserId = userId,
                ),
            )
            views.setOnClickPendingIntent(
                R.id.live_activity_btn_allow,
                buildPermissionPendingIntent(
                    context = context,
                    requestCode = REQUEST_CODE_ALLOW,
                    activityId = state.activityId,
                    workspaceId = state.workspaceId,
                    sessionId = permissionItem.id,
                    requestId = permissionItem.permissionRequestId,
                    action = "allow",
                    recipientUserId = userId,
                ),
            )
        } else {
            views.setViewVisibility(R.id.live_activity_permission_actions, View.GONE)
        }

        if (responseState != null) {
            views.setViewVisibility(R.id.live_activity_permission_feedback, View.VISIBLE)
            views.setTextViewText(R.id.live_activity_permission_feedback, formatPermissionState(context, responseState))
            views.setTextColor(R.id.live_activity_permission_feedback, permissionFeedbackColor(responseState))
            views.setInt(
                R.id.live_activity_permission_feedback,
                "setBackgroundResource",
                permissionFeedbackBackground(responseState),
            )
        } else {
            views.setViewVisibility(R.id.live_activity_permission_feedback, View.GONE)
        }
    } else {
        views.setViewVisibility(R.id.live_activity_permission_card, View.GONE)
    }

    val rowItems = if (permissionItem != null) {
        visibleItems.filter { it.id != permissionItem.id }.take(2)
    } else {
        visibleItems
    }

    if (rowItems.isEmpty()) {
        views.setViewVisibility(R.id.live_activity_rows, View.GONE)
    } else {
        views.setViewVisibility(R.id.live_activity_rows, View.VISIBLE)
        rowItems.forEachIndexed { index, item ->
            val row = RemoteViews(context.packageName, R.layout.notification_live_activity_row)
            row.setImageViewResource(R.id.live_activity_row_dot, statusDotDrawable(item.status))
            val statusLabel = item.permissionResponseState?.let { formatPermissionState(context, it) }
                ?: formatStatusLabel(context, item.status)
            row.setTextViewText(R.id.live_activity_row_status, statusLabel)
            row.setTextColor(R.id.live_activity_row_status, statusTextColor(item))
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

    val displayedCount = rowItems.size + if (permissionItem != null) 1 else 0
    val extraCount = (state.totalCount - displayedCount).coerceAtLeast(0)
    if (extraCount > 0) {
        views.setViewVisibility(R.id.live_activity_more, View.VISIBLE)
        views.setTextViewText(R.id.live_activity_more, context.getString(R.string.live_activity_more_count, extraCount))
    } else {
        views.setViewVisibility(R.id.live_activity_more, View.GONE)
    }

    return views
}

/**
 * Renders the exact iOS `LodyAgentLogo` rounded 22×18 dp badge with brand color background
 * and centered white 12×12 dp vector mark (or crisp bold fallback monogram).
 */
internal fun renderAgentBadgeBitmap(context: Context, rawKind: String, fallbackText: String): Bitmap {
    val density = context.resources.displayMetrics.density.coerceAtLeast(2f)
    val widthPx = (22f * density).toInt().coerceAtLeast(1)
    val heightPx = (18f * density).toInt().coerceAtLeast(1)
    val radiusPx = 5f * density
    val kind = ConversationActivityPolicy.normalizeAgentLogoKind(rawKind)

    val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)

    val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = agentBadgeBackgroundColor(kind)
        style = Paint.Style.FILL
    }
    canvas.drawRoundRect(RectF(0f, 0f, widthPx.toFloat(), heightPx.toFloat()), radiusPx, radiusPx, bgPaint)

    val drawableRes = agentBadgeDrawableRes(kind)
    if (drawableRes != null) {
        val drawable = try {
            context.getDrawable(drawableRes)?.mutate()
        } catch (_: Resources.NotFoundException) {
            // Framework vector inflation can fail for an individual mark. Keep the card usable.
            null
        }
        if (drawable != null) {
            val iconSize = (12f * density).toInt().coerceAtLeast(1)
            val left = (widthPx - iconSize) / 2
            val top = (heightPx - iconSize) / 2
            drawable.setBounds(left, top, left + iconSize, top + iconSize)
            drawable.colorFilter = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
            drawable.draw(canvas)
            return bitmap
        }
    }

    val label = if (kind == "mimo") "mi" else fallbackText.trim().ifEmpty { "AI" }.take(2).uppercase()
    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = (if (kind == "mimo") 9f else 9.5f) * density
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    val metrics = textPaint.fontMetrics
    val baseline = heightPx / 2f - (metrics.ascent + metrics.descent) / 2f
    canvas.drawText(label, widthPx / 2f, baseline, textPaint)
    return bitmap
}

private fun agentBadgeBackgroundColor(kind: String): Int = when (kind) {
    "codex" -> 0xFF1C2624.toInt()
    "claude" -> 0xFFD16E40.toInt()
    "deepseek" -> 0xFF2966E6.toInt()
    "mimo" -> 0xFFFF6B00.toInt()
    "minimax" -> 0xFF3338E0.toInt()
    else -> 0x1FFFFFFF
}

private fun agentBadgeDrawableRes(kind: String): Int? = when (kind) {
    "codex" -> R.drawable.lody_agent_codex
    "claude" -> R.drawable.lody_agent_claude
    "kimi" -> R.drawable.lody_agent_kimi
    "deepseek" -> R.drawable.lody_agent_deepseek
    "antigravity" -> R.drawable.lody_agent_antigravity_acp
    "devin" -> R.drawable.lody_agent_devin
    "grok" -> R.drawable.lody_agent_grok
    "pi" -> R.drawable.lody_agent_pi_acp
    "bub" -> R.drawable.lody_agent_bub
    "dimcode" -> R.drawable.lody_agent_dimcode
    "glm" -> R.drawable.lody_agent_glm
    "minimax" -> R.drawable.lody_agent_minimax
    "cursor" -> R.drawable.lody_agent_cursor
    "gemini" -> R.drawable.lody_agent_gemini
    else -> null
}

private fun statusDotDrawable(status: ConversationActivityPolicy.ActivityStatus): Int = when (status) {
    ConversationActivityPolicy.ActivityStatus.PERMISSION -> R.drawable.bg_live_activity_dot_permission
    ConversationActivityPolicy.ActivityStatus.QUESTION -> R.drawable.bg_live_activity_dot_question
    ConversationActivityPolicy.ActivityStatus.RUNNING -> R.drawable.bg_live_activity_dot_running
    ConversationActivityPolicy.ActivityStatus.UNREAD -> R.drawable.bg_live_activity_dot_unread
}

private fun statusTextColor(item: ConversationActivityPolicy.ActivityItem): Int {
    item.permissionResponseState?.let { return permissionFeedbackColor(it) }
    return when (item.status) {
        ConversationActivityPolicy.ActivityStatus.PERMISSION -> COLOR_PERMISSION
        ConversationActivityPolicy.ActivityStatus.QUESTION -> COLOR_QUESTION
        ConversationActivityPolicy.ActivityStatus.RUNNING -> COLOR_RUNNING
        ConversationActivityPolicy.ActivityStatus.UNREAD -> COLOR_UNREAD
    }
}

private fun permissionFeedbackColor(state: ConversationActivityPolicy.PermissionResponseState): Int = when (state) {
    ConversationActivityPolicy.PermissionResponseState.SENDING -> COLOR_PERMISSION
    ConversationActivityPolicy.PermissionResponseState.ALLOWED -> COLOR_UNREAD
    ConversationActivityPolicy.PermissionResponseState.REJECTED -> COLOR_REJECTED
    ConversationActivityPolicy.PermissionResponseState.FAILED,
    ConversationActivityPolicy.PermissionResponseState.TIMED_OUT,
    -> COLOR_FAILED
}

private fun permissionFeedbackBackground(state: ConversationActivityPolicy.PermissionResponseState): Int = when (state) {
    ConversationActivityPolicy.PermissionResponseState.SENDING -> R.drawable.bg_live_activity_feedback_sending
    ConversationActivityPolicy.PermissionResponseState.ALLOWED -> R.drawable.bg_live_activity_feedback_allowed
    ConversationActivityPolicy.PermissionResponseState.REJECTED -> R.drawable.bg_live_activity_feedback_rejected
    ConversationActivityPolicy.PermissionResponseState.FAILED,
    ConversationActivityPolicy.PermissionResponseState.TIMED_OUT,
    -> R.drawable.bg_live_activity_feedback_failed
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

private fun buildPermissionPendingIntent(
    context: Context,
    requestCode: Int,
    activityId: String,
    workspaceId: String,
    sessionId: String,
    requestId: String,
    action: String,
    recipientUserId: String,
): PendingIntent {
    val intent = Intent(context, LiveActivityPermissionReceiver::class.java)
        .setAction(ACTION_LIVE_ACTIVITY_PERMISSION)
        .putExtra(EXTRA_ACTIVITY_ID, activityId)
        .putExtra(EXTRA_WORKSPACE_ID, workspaceId)
        .putExtra(EXTRA_SESSION_ID, sessionId)
        .putExtra(EXTRA_REQUEST_ID, requestId)
        .putExtra(EXTRA_ACTION, action)
        .putExtra(EXTRA_RECIPIENT_USER_ID, recipientUserId)
    return PendingIntent.getBroadcast(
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

private fun formatPermissionState(context: Context, state: ConversationActivityPolicy.PermissionResponseState): String =
    when (state) {
        ConversationActivityPolicy.PermissionResponseState.SENDING -> context.getString(R.string.live_activity_permission_sending)
        ConversationActivityPolicy.PermissionResponseState.ALLOWED -> context.getString(R.string.live_activity_permission_allowed)
        ConversationActivityPolicy.PermissionResponseState.REJECTED -> context.getString(R.string.live_activity_permission_rejected)
        ConversationActivityPolicy.PermissionResponseState.FAILED -> context.getString(R.string.live_activity_permission_failed)
        ConversationActivityPolicy.PermissionResponseState.TIMED_OUT -> context.getString(R.string.live_activity_permission_timed_out)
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
