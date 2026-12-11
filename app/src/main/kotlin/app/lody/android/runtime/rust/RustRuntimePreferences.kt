package app.lody.android.runtime.rust

import android.content.Context
import app.lody.android.runtime.RoostPreferences

/**
 * Backend cutover & Developer fallback preferences for [RustCloudRuntime].
 *
 * Cutover policy (`D1`): when native `liblody_mobile_uniffi.so` + UniFFI bindings are loaded and
 * the internal Developer WebView fallback switch is OFF (the default), launch directly into
 * [RustCloudRuntime] with zero offscreen `NetworkRuntime.html` WebView warm-up.
 * When native libraries are absent (standalone CI) or fallback is toggled ON, safely fall back to
 * legacy [app.lody.android.runtime.ReadOnlyCloudRuntime] / [app.lody.android.runtime.WebViewRuntime].
 */
internal object RustRuntimePreferences {
    private const val PREFS_NAME = "lody.beta"
    private const val KEY_WEBVIEW_FALLBACK = "rustWebViewFallback"

    private fun preferences(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun webViewFallback(context: Context): Boolean =
        preferences(context).getBoolean(KEY_WEBVIEW_FALLBACK, false)

    fun setWebViewFallback(context: Context, value: Boolean) {
        preferences(context).edit().putBoolean(KEY_WEBVIEW_FALLBACK, value).apply()
    }

    fun webViewFallbackActive(context: Context): Boolean =
        RoostPreferences.developer(context) && webViewFallback(context)

    fun shouldUseRust(
        context: Context,
        nativeAvailable: Boolean = UniFfiMobileClientFactory.isNativeLibraryAvailable(),
    ): Boolean = nativeAvailable && !webViewFallbackActive(context)
}
