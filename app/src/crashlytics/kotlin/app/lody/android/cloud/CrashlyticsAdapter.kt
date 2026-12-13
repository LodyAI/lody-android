package app.lody.android.cloud

import android.content.Context
import app.lody.android.BackendEnvironment
import app.lody.android.BuildConfig
import app.lody.android.diagnostics.Diagnostics
import app.lody.android.diagnostics.DiagnosticsStore
import com.google.firebase.crashlytics.FirebaseCrashlytics

internal fun openCrashReports(context: Context, verifiedAccount: () -> String?): CrashReports? = runCatching {
    val sdk = FirebaseCrashlytics.getInstance()
    val prefs = context.getSharedPreferences("lody-crash-reports", Context.MODE_PRIVATE)
    val key = DiagnosticsStore.correlation(BuildConfig.FIREBASE_APP_ID + BackendEnvironment.storageSuffix)
    val previous = prefs.getString(key, null)
    // Consume the previous process's authorization before account restoration. An unverified
    // run must not inherit it. Never pass the owner or any account identifiers to Firebase.
    check(prefs.edit().clear().commit())
    val reports = CrashReports(
        previousOwner = previous,
        verifiedAccount = verifiedAccount,
        storeOwner = { owner -> check(prefs.edit().putString(key, owner).commit()) },
        send = sdk::sendUnsentReports,
        discard = sdk::deleteUnsentReports,
        context = { foreground ->
            sdk.setCustomKey("foreground", foreground)
            Diagnostics.liveSnapshot()?.let {
                sdk.setCustomKey("runtime_backend", it.runtimeBackend)
                sdk.setCustomKey("catalog_phase", it.catalogPhase)
                sdk.setCustomKey("session_count", it.sessions)
            }
        },
    )
    sdk.checkForUnsentReports().addOnCompleteListener { task ->
        if (task.isSuccessful) reports.onPending(task.result)
    }
    reports
}.getOrNull()
