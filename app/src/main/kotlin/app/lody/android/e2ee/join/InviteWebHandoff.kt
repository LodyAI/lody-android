package app.lody.android.e2ee.join

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/**
 * Opens an invite's HTTPS URL in an external browser so web can finish a join Android cannot.
 * Lody owns a verified App Link for `lody.ai`, so a plain `ACTION_VIEW` would loop back into the
 * app: the target is resolved explicitly as a browser that is not Lody, and only if none exists a
 * chooser that excludes Lody's own activities is shown.
 */
internal object InviteWebHandoff {
    /** The system resolver's package: a default that is not a real browser. */
    private const val RESOLVER_PACKAGE = "android"

    /** The default browser when usable, else the first other browser; never Lody or the resolver. */
    fun selectBrowser(self: String, defaultBrowser: String?, candidates: List<String>): String? {
        fun usable(packageName: String?) = !packageName.isNullOrBlank() && packageName != self && packageName != RESOLVER_PACKAGE
        return defaultBrowser?.takeIf(::usable) ?: candidates.firstOrNull(::usable)
    }

    fun open(context: Context, url: String): Boolean {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val packageManager = context.packageManager
        val view = Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // A neutral HTTPS probe finds browsers without matching Lody's own `lody.ai` App Link.
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).addCategory(Intent.CATEGORY_BROWSABLE)
        val defaultBrowser = runCatching {
            packageManager.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        }.getOrNull()
        val candidates = runCatching {
            packageManager.queryIntentActivities(probe, PackageManager.MATCH_ALL).mapNotNull { it.activityInfo?.packageName }.distinct()
        }.getOrDefault(emptyList())
        selectBrowser(context.packageName, defaultBrowser, candidates)?.let { browser ->
            try {
                context.startActivity(Intent(view).setPackage(browser))
                return true
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
        val own = runCatching {
            packageManager.queryIntentActivities(view, PackageManager.MATCH_ALL)
                .mapNotNull { it.activityInfo }
                .filter { it.packageName == context.packageName }
                .map { ComponentName(it.packageName, it.name) }
        }.getOrDefault(emptyList())
        val chooser = Intent.createChooser(view, null)
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, own.toTypedArray())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(chooser)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}
