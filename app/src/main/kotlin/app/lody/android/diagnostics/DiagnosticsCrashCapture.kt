package app.lody.android.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Captures sanitized crash telemetry without collecting user content or free-form exception messages:
 * 1. Synchronous [Thread.UncaughtExceptionHandler] recording exception class, cause class, coarse
 *    thread kind, and top sanitized stack frames before delegating to the system handler.
 * 2. Historical OS process exits (`ActivityManager.getHistoricalProcessExitReasons`, API 30+)
 *    catching native crashes (Rust/WebView/QuickJS), ANRs, and OOM/LMK kills on the next launch.
 */
internal object DiagnosticsCrashCapture {
    private const val PREFS_NAME = "lody-diagnostics-meta"
    private const val KEY_LAST_EXIT_TS = "last_exit_timestamp"
    private const val MAX_STACK_FRAMES = 12
    private const val MAX_STACK_CHARS = 1500
    private val installed = AtomicBoolean(false)

    private val SAFE_FRAME_PREFIXES = listOf(
        "app.lody.android.",
        "uniffi.",
        "android.",
        "androidx.",
        "java.",
        "javax.",
        "kotlin.",
        "kotlinx.",
        "okhttp3.",
        "okio.",
        "coil3.",
        "com.google.",
        "com.onesignal.",
    )
    private val SAFE_IDENT = Regex("^[A-Za-z0-9_.$<>-]+$")
    private val SAFE_FILE = Regex("^[A-Za-z0-9_.-]+$")

    /** Installs a chaining default uncaught exception handler at most once per process. */
    fun installUncaughtHandler(store: DiagnosticsStore) {
        if (!installed.compareAndSet(false, true)) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                store.recordSync("app", "uncaught_exception", crashFields(thread.name, throwable))
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    /** Records sanitized fields for an uncaught throwable (never includes `throwable.message`). */
    internal fun crashFields(threadName: String?, throwable: Throwable): Map<String, String> {
        val fields = LinkedHashMap<String, String>()
        fields["exceptionClass"] = sanitizeClassName(throwable.javaClass.name)
        val rootCause = generateSequence(throwable.cause) { it.cause }.lastOrNull()
        if (rootCause != null && rootCause !== throwable) {
            fields["causeClass"] = sanitizeClassName(rootCause.javaClass.name)
        }
        fields["threadKind"] = classifyThread(threadName)
        val stack = formatSanitizedStack(rootCause ?: throwable)
        if (stack.isNotEmpty()) {
            fields["stack"] = stack
        }
        return fields
    }

    internal fun sanitizeClassName(raw: String?): String {
        if (raw.isNullOrBlank()) return "UnknownException"
        val trimmed = raw.take(128)
        return if (Regex("^[A-Za-z0-9_.$]{1,128}$").matches(trimmed)) trimmed else "UnknownException"
    }

    internal fun classifyThread(name: String?): String {
        val lower = name?.lowercase().orEmpty()
        return when {
            lower == "main" -> "main"
            lower.contains("lody-runtime-decode") -> "runtime_decode"
            lower.contains("lody-diagnostics") -> "diagnostics"
            lower.contains("defaultdispatcher") || lower.contains("kotlinx.coroutines") -> "coroutine_worker"
            lower.startsWith("binder:") -> "binder"
            lower.contains("okhttp") -> "okhttp"
            lower.contains("webview") || lower.contains("chromium") -> "webview"
            else -> "other"
        }
    }

    internal fun formatSanitizedStack(throwable: Throwable): String {
        val frames = throwable.stackTrace ?: return ""
        val out = StringBuilder()
        var count = 0
        for (frame in frames) {
            if (count >= MAX_STACK_FRAMES) break
            val className = frame.className.orEmpty()
            val methodName = frame.methodName.orEmpty()
            if (!SAFE_IDENT.matches(className) || !SAFE_IDENT.matches(methodName)) continue
            val shortClass = if (SAFE_FRAME_PREFIXES.any { className.startsWith(it) }) {
                className.removePrefix("app.lody.android.")
            } else {
                className.substringAfterLast('.').ifEmpty { "Unknown" }
            }
            val location = buildString {
                val file = frame.fileName?.takeIf { SAFE_FILE.matches(it) }
                if (file != null) {
                    append('(').append(file)
                    if (frame.lineNumber > 0) append(':').append(frame.lineNumber)
                    append(')')
                } else if (frame.isNativeMethod) {
                    append("(Native)")
                }
            }
            val token = "$shortClass.$methodName$location"
            val sep = if (out.isEmpty()) "" else " | "
            if (out.length + sep.length + token.length > MAX_STACK_CHARS) break
            out.append(sep).append(token)
            count++
        }
        return out.toString()
    }

    /**
     * Reads OS-recorded historical process exits on Android 11+ (API 30+), deduplicated by
     * timestamp so each prior crash/ANR/LMK kill is recorded once on the next launch.
     */
    fun recordHistoricalProcessExits(context: Context, store: DiagnosticsStore) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
            val exits = am.getHistoricalProcessExitReasons(context.packageName, 0, 5)
            if (exits.isEmpty()) return
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val lastRecorded = prefs.getLong(KEY_LAST_EXIT_TS, 0L)
            val unseen = exits
                .filter { it.timestamp > lastRecorded }
                .sortedBy { it.timestamp }
            if (unseen.isEmpty()) return
            var newestTs = lastRecorded
            for (info in unseen) {
                val fields = buildMap {
                    put("exitReason", mapExitReason(info.reason))
                    put("exitStatus", info.status.toString())
                    put("importance", info.importance.toString())
                    if (info.pss > 0L) put("pssKb", info.pss.toString())
                    if (info.rss > 0L) put("rssKb", info.rss.toString())
                    if (info.timestamp > 0L) put("exitAt", info.timestamp.toString())
                }
                store.record("app", "previous_process_exit", fields)
                if (info.timestamp > newestTs) newestTs = info.timestamp
            }
            prefs.edit().putLong(KEY_LAST_EXIT_TS, newestTs).apply()
        }
    }

    internal fun mapExitReason(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "crash_native"
        ApplicationExitInfo.REASON_ANR -> "anr"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low_memory"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive_resource_usage"
        ApplicationExitInfo.REASON_EXIT_SELF -> "exit_self"
        ApplicationExitInfo.REASON_SIGNALED -> "signaled"
        ApplicationExitInfo.REASON_FREEZER -> "freezer"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "user_requested"
        ApplicationExitInfo.REASON_USER_STOPPED -> "user_stopped"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dependency_died"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "initialization_failure"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission_change"
        ApplicationExitInfo.REASON_OTHER -> "other"
        else -> "unknown"
    }
}
