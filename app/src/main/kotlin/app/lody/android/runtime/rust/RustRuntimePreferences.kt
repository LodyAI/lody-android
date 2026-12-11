package app.lody.android.runtime.rust

import android.content.Context

/**
 * Internal Developer/Debug opt-in gate for routing `LodyApplication.createRuntime` to
 * [RustCloudRuntime]. Off by default (`D1` zero-regression protection for existing `CloudRuntime`).
 */
internal object RustRuntimePreferences {
    private fun preferences(context: Context) =
        context.getSharedPreferences("lody.beta", Context.MODE_PRIVATE)

    fun experiment(context: Context): Boolean =
        preferences(context).getBoolean("rustCloudRuntime", false)

    fun enabled(context: Context): Boolean =
        app.lody.android.runtime.RoostPreferences.developer(context) && experiment(context)

    fun setExperiment(context: Context, value: Boolean) {
        preferences(context).edit().putBoolean("rustCloudRuntime", value).apply()
    }
}
