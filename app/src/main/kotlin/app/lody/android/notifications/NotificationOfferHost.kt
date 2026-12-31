package app.lody.android.notifications

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalFocusManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest

/** Lets the message land in its conversation before anything covers it. */
private const val AFTER_SEND_MILLIS = 1_700L

/**
 * Offers session alerts once, after a message the user sent: before that there is nothing to be
 * notified about. With something else open it waits for a later message. An installation that was
 * already asked, by this page or by the earlier request at sign-in, is left alone.
 */
@Composable
internal fun NotificationOfferHost(sends: Flow<Unit>, uncovered: Boolean, onRequest: () -> Unit) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val activity = LocalActivity.current ?: return
    val focus = LocalFocusManager.current
    val clear by rememberUpdatedState(uncovered)
    var offering by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(sends) {
        val prefs = activity.getSharedPreferences("push-permission-v1", Context.MODE_PRIVATE)
        sends.collectLatest {
            if (prefs.getBoolean("requested", false) || granted(activity)) return@collectLatest
            delay(AFTER_SEND_MILLIS)
            // A sheet, menu or dialog has a window of its own, which takes focus from the activity's.
            if (!clear || !activity.hasWindowFocus()) return@collectLatest
            prefs.edit().putBoolean("requested", true).apply()
            focus.clearFocus()
            offering = true
        }
    }
    if (offering) NotificationOfferSheet(onTurnOn = { offering = false; onRequest() }, onDismiss = { offering = false })
}

private fun granted(activity: Activity) =
    activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
