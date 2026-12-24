package app.lody.android.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.lody.android.LodyApplication
import kotlinx.coroutines.launch

internal const val ACTION_LIVE_ACTIVITY_DISMISS = "app.lody.android.action.LIVE_ACTIVITY_DISMISS"

internal const val EXTRA_ACTIVITY_ID = "live_activity_id"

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
