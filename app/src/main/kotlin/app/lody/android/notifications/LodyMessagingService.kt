package app.lody.android.notifications

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import app.lody.android.LodyApplication
import app.lody.android.R
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.launch

/** OneSignal owns its marked payloads; only direct FCM notifications are displayed here. */
class LodyMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        val app = application as LodyApplication
        app.applicationScope.launch { app.notifications.refresh() }
    }
    override fun onMessageReceived(message: RemoteMessage) {
        if (message.data.containsKey("custom")) return
        val app = application as LodyApplication
        if (message.data["type"] == "live_activity") {
            app.applicationScope.launch {
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return@launch
                app.liveActivities.onRemotePush(message.data)
            }
            return
        }
        if (message.data["type"] == "sealed") {
            app.applicationScope.launch {
                if (!app.notifications.canDisplayDirect()) return@launch
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return@launch
                val shown = resolveSealedPush(message.data, app.account.state.value.account?.id, app.sealedNotificationKeys, getString(R.string.notification_sealed_fallback_body)) ?: return@launch
                val lockScreen = shown.lockScreenPublicVersion()
                val id = message.data["eventId"]?.hashCode() ?: message.messageId?.hashCode() ?: message.data.hashCode()
                postLodyNotification(this@LodyMessagingService, id, shown.title, shown.body, shown.route, message.data["recipientUserId"],
                    publicTitle = lockScreen?.first, publicBody = lockScreen?.second)
            }
            return
        }
        app.applicationScope.launch {
            if (!app.notifications.canDisplayDirect()) return@launch
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return@launch
            val alert = message.notification ?: return@launch
            val recipient = message.data["recipientUserId"]
            if (recipient.isNullOrBlank() || recipient != app.account.state.value.account?.id) return@launch
            val route = message.data["route"]?.takeIf { PushRoute.fromPath(it) != null }
            val id = message.messageId?.hashCode() ?: message.data.hashCode()
            postLodyNotification(this@LodyMessagingService, id, alert.title, alert.body, route, recipient)
        }
    }
}
