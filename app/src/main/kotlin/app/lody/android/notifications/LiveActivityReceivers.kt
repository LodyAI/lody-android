package app.lody.android.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.lody.android.LodyApplication
import kotlinx.coroutines.launch

internal const val ACTION_LIVE_ACTIVITY_PERMISSION = "app.lody.android.action.LIVE_ACTIVITY_PERMISSION"
internal const val ACTION_LIVE_ACTIVITY_DISMISS = "app.lody.android.action.LIVE_ACTIVITY_DISMISS"

internal const val EXTRA_ACTIVITY_ID = "live_activity_id"
internal const val EXTRA_WORKSPACE_ID = "live_activity_workspace_id"
internal const val EXTRA_SESSION_ID = "live_activity_session_id"
internal const val EXTRA_REQUEST_ID = "live_activity_request_id"
internal const val EXTRA_ACTION = "live_activity_action"
internal const val EXTRA_RECIPIENT_USER_ID = "live_activity_recipient_user_id"

/** Handles one-tap Allow / Reject permission buttons on the Live Update notification. */
class LiveActivityPermissionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_LIVE_ACTIVITY_PERMISSION) return
        val activityId = intent.getStringExtra(EXTRA_ACTIVITY_ID) ?: return
        val workspaceId = intent.getStringExtra(EXTRA_WORKSPACE_ID) ?: return
        val sessionId = intent.getStringExtra(EXTRA_SESSION_ID) ?: return
        val requestId = intent.getStringExtra(EXTRA_REQUEST_ID) ?: return
        val action = intent.getStringExtra(EXTRA_ACTION) ?: return
        val recipientUserId = intent.getStringExtra(EXTRA_RECIPIENT_USER_ID) ?: return

        val app = context.applicationContext as? LodyApplication ?: return
        val pending = goAsync()
        app.applicationScope.launch {
            try {
                app.liveActivities.handlePermissionAction(
                    activityId = activityId,
                    workspaceId = workspaceId,
                    sessionId = sessionId,
                    requestId = requestId,
                    action = action,
                    recipientUserId = recipientUserId,
                )
            } finally {
                pending.finish()
            }
        }
    }
}

/** Tracks dismissal of a completed Live Update summary so it is not immediately re-posted. */
class LiveActivityDismissReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_LIVE_ACTIVITY_DISMISS) return
        val activityId = intent.getStringExtra(EXTRA_ACTIVITY_ID)
        val app = context.applicationContext as? LodyApplication ?: return
        val pending = goAsync()
        app.applicationScope.launch {
            try {
                app.liveActivities.onSummaryDismissed(activityId)
            } finally {
                pending.finish()
            }
        }
    }
}
