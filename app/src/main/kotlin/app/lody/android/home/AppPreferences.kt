package app.lody.android.home

import android.content.Context

/** iOS `LodyPreferences`: what a message sent while the agent works does (queue, or guide the reply). */
object AppPreferences {
    const val QUEUE = "queue"
    const val GUIDE = "guide"
    private const val FILE = "lody.preferences"
    private const val QUEUED = "queuedMessageBehavior"
    private const val LIVE_ACTIVITIES = "liveActivitiesEnabled"
    private const val SEALED_LOCK_SCREEN = "sealedLockScreenContent"

    fun queuedMessageBehavior(context: Context): String =
        if (context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(QUEUED, QUEUE) == GUIDE) GUIDE else QUEUE

    fun saveQueuedMessageBehavior(context: Context, value: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(QUEUED, if (value == GUIDE) GUIDE else QUEUE).apply()
    }

    fun liveActivitiesEnabled(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(LIVE_ACTIVITIES, true)

    fun saveLiveActivitiesEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putBoolean(LIVE_ACTIVITIES, enabled).apply()
    }

    /** Encrypted-workspace pushes: show the decrypted text on the lock screen (default on). */
    fun sealedLockScreenContent(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(SEALED_LOCK_SCREEN, true)

    fun saveSealedLockScreenContent(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putBoolean(SEALED_LOCK_SCREEN, enabled).apply()
    }
}
