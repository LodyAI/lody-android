package app.lody.android.diagnostics

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import app.lody.android.BackendEnvironment
import app.lody.android.BuildConfig
import app.lody.android.chat.MaxClipboardBytes
import java.io.File

/**
 * App-wide diagnostics facade. Safe to call before [install] (e.g. in pure JVM unit tests):
 * calls silently no-op until [LodyApplication] installs the persistent store.
 */
object Diagnostics {
    @Volatile
    private var installedStore: DiagnosticsStore? = null

    @Volatile
    private var liveSnapshotProvider: (() -> DiagnosticsLiveSnapshot?)? = null

    internal val store: DiagnosticsStore?
        get() = installedStore

    internal fun install(
        context: Context,
        runtimeBackendProvider: () -> String,
        snapshotProvider: () -> DiagnosticsLiveSnapshot?,
    ): DiagnosticsStore {
        val appContext = context.applicationContext
        val dir = File(appContext.noBackupFilesDir, "diagnostics" + BackendEnvironment.storageSuffix)
        val created = DiagnosticsStore(
            directory = dir,
            process = DiagnosticsStore.PROCESS_APP,
            environment = {
                val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
                val model = Build.MODEL?.trim().orEmpty()
                val device = when {
                    manufacturer.isEmpty() && model.isEmpty() -> "Android"
                    model.startsWith(manufacturer, ignoreCase = true) -> model
                    manufacturer.isEmpty() -> model
                    else -> "$manufacturer $model"
                }
                DiagnosticsEnvironment(
                    appVersion = BuildConfig.VERSION_NAME,
                    buildCode = BuildConfig.VERSION_CODE.toString(),
                    osVersion = Build.VERSION.RELEASE ?: "unknown",
                    apiLevel = Build.VERSION.SDK_INT,
                    device = device,
                    runtimeBackend = runtimeBackendProvider(),
                )
            },
        )
        installedStore = created
        liveSnapshotProvider = snapshotProvider
        DiagnosticsCrashCapture.installUncaughtHandler(created)
        DiagnosticsCrashCapture.recordHistoricalProcessExits(appContext, created)
        return created
    }

    /** Test hook allowing JVM tests to attach an isolated store without an Android Context. */
    internal fun installForTest(
        store: DiagnosticsStore?,
        snapshotProvider: (() -> DiagnosticsLiveSnapshot?)? = null,
    ) {
        installedStore = store
        liveSnapshotProvider = snapshotProvider
    }

    fun record(category: String, event: String, fields: Map<String, String> = emptyMap()) {
        installedStore?.record(category, event, fields)
    }

    fun flush() {
        installedStore?.flush()
    }

    fun liveSnapshot(): DiagnosticsLiveSnapshot? = runCatching { liveSnapshotProvider?.invoke() }.getOrNull()

    fun exportDirectory(context: Context): File = File(context.cacheDir, "diagnostics-export")

    fun shareFile(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.images", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(file.name, uri)
        context.startActivity(Intent.createChooser(send, null))
    }

    /** Copies diagnostics text for [windowSeconds], returning copy metadata. */
    internal fun buildCopyText(windowSeconds: Int): CopyDiagnosticsResult {
        val activeStore = installedStore ?: throw IllegalStateException("Diagnostics store unavailable")
        return activeStore.copyableText(
            windowSeconds = windowSeconds,
            liveSnapshot = liveSnapshot(),
            maxClipboardBytes = MaxClipboardBytes,
        )
    }

    internal fun buildExportFile(context: Context, windowSeconds: Int): File {
        val activeStore = installedStore ?: throw IllegalStateException("Diagnostics store unavailable")
        return activeStore.exportFile(
            exportRoot = exportDirectory(context),
            windowSeconds = windowSeconds,
            liveSnapshot = liveSnapshot(),
        )
    }
}
