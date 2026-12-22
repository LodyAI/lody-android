package app.lody.android.runtime.rust

import android.content.Context
import androidx.annotation.VisibleForTesting
import app.lody.android.runtime.RoostPreferences

/**
 * Backend cutover and exposure guardrail preferences for [RustCloudRuntime].
 *
 * The switch selects the Rust **runtime** (sync, sessions, encrypted workspaces) and is OFF by
 * default, even when `liblody_mobile_uniffi.so` is packaged, until Wave H2/H4b wire the complete
 * Rust engine and UniFFI contract. [shouldUseRust] activates it only with Developer mode + explicit
 * opt-in (or [exposureEnabledOverride] in tests) and native `.so` availability. Turning the opt-in
 * off is the only way back to the WebView runtime.
 *
 * The switch does not gate every use of the library. The pure Today rich helpers ([UniFfiTodayRich]:
 * image display box, thumbhash, node link) call it whenever it is packaged, regardless of the switch,
 * because they are stateless and have no Kotlin fallback.
 */
internal object RustRuntimePreferences {
    private const val PREFS_NAME = "lody.beta"
    private const val KEY_RUST_EXPOSURE_ENABLED = "rustRuntimeExposureEnabled"

    @Volatile
    @VisibleForTesting
    internal var exposureEnabledOverride: Boolean? = null

    private fun preferences(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun rustExposureEnabled(context: Context): Boolean =
        preferences(context).getBoolean(KEY_RUST_EXPOSURE_ENABLED, false)

    fun setRustExposureEnabled(context: Context, value: Boolean) {
        preferences(context).edit().putBoolean(KEY_RUST_EXPOSURE_ENABLED, value).apply()
    }

    fun isExposureGateOpen(context: Context): Boolean =
        exposureEnabledOverride ?: (RoostPreferences.developer(context) && rustExposureEnabled(context))

    /**
     * The exposure gate is checked first, and `liblody_mobile_uniffi.so` is probed only behind it. A
     * default argument would run `System.loadLibrary` on every cold start, even with the switch off.
     */
    fun shouldUseRust(
        context: Context,
        nativeAvailable: Boolean? = null,
        exposureGateOpen: Boolean = isExposureGateOpen(context),
    ): Boolean = exposureGateOpen &&
        (nativeAvailable ?: UniFfiMobileClientFactory.isNativeLibraryAvailable())

    @VisibleForTesting
    internal fun resetForTests() {
        exposureEnabledOverride = null
    }
}
