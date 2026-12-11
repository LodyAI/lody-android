package app.lody.android.runtime.rust

import android.content.Context
import androidx.annotation.VisibleForTesting
import app.lody.android.runtime.RoostPreferences

/**
 * Backend cutover, exposure guardrail, and Developer fallback preferences for [RustCloudRuntime].
 *
 * Wave H4a exposure guardrail: [shouldUseRust] is OFF by default even when `liblody_mobile_uniffi.so`
 * is packaged in a transitional build, until Wave H2/H4b wire the complete Rust engine and UniFFI
 * contract. Activation requires Developer mode + explicit opt-in (or [exposureEnabledOverride] in tests),
 * native `.so` availability, and Developer WebView fallback OFF.
 */
internal object RustRuntimePreferences {
    private const val PREFS_NAME = "lody.beta"
    private const val KEY_WEBVIEW_FALLBACK = "rustWebViewFallback"
    private const val KEY_RUST_EXPOSURE_ENABLED = "rustRuntimeExposureEnabled"

    @Volatile
    @VisibleForTesting
    internal var exposureEnabledOverride: Boolean? = null

    private fun preferences(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun webViewFallback(context: Context): Boolean =
        preferences(context).getBoolean(KEY_WEBVIEW_FALLBACK, false)

    fun setWebViewFallback(context: Context, value: Boolean) {
        preferences(context).edit().putBoolean(KEY_WEBVIEW_FALLBACK, value).apply()
    }

    fun webViewFallbackActive(context: Context): Boolean =
        RoostPreferences.developer(context) && webViewFallback(context)

    fun rustExposureEnabled(context: Context): Boolean =
        preferences(context).getBoolean(KEY_RUST_EXPOSURE_ENABLED, false)

    fun setRustExposureEnabled(context: Context, value: Boolean) {
        preferences(context).edit().putBoolean(KEY_RUST_EXPOSURE_ENABLED, value).apply()
    }

    fun isExposureGateOpen(context: Context): Boolean =
        exposureEnabledOverride ?: (RoostPreferences.developer(context) && rustExposureEnabled(context))

    fun shouldUseRust(
        context: Context,
        nativeAvailable: Boolean = UniFfiMobileClientFactory.isNativeLibraryAvailable(),
        exposureGateOpen: Boolean = isExposureGateOpen(context),
    ): Boolean = exposureGateOpen && nativeAvailable && !webViewFallbackActive(context)

    @VisibleForTesting
    internal fun resetForTests() {
        exposureEnabledOverride = null
    }
}
