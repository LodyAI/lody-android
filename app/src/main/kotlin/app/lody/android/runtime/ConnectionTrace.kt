package app.lody.android.runtime

import android.os.SystemClock
import android.util.Log
import app.lody.android.BuildConfig
import app.lody.android.diagnostics.Diagnostics

/**
 * Runtime diagnostics and debug timings.
 * Strictly allowlisted stage labels, coarse stream kinds, and regex-validated error codes only:
 * never logs URLs, tokens, account/machine/session IDs, or payloads.
 */
internal object ConnectionTrace {
    private val DEBUG_STAGES = setOf(
        "capability_config_missing",
        "capability_auth_required",
        "capability_binary_missing",
        "capability_timeout",
        "capability_denied",
        "capability_unsupported",
        "capability_provider_failed",
        "capability_refresh_failed",
        "capability_refresh_replied",
        "grant_ok",
        "grant_cache_hit",
        "grant_failed",
        "connect_ok",
        "connect_failed",
        "repo_join",
        "bootstrap",
        "bootstrap_ok",
        "network_error",
        "timeout",
        "unauthorized",
        "forbidden",
        "network_validated",
        "synced",
        "repo_storage_backend",
        "repo_room_recovered",
        "repo_synced",
        "runtime_recover",
        "runtime_failed",
    )

    /** Repo persistence and room failure stages observable in both debug and release builds. */
    private val REPO_ERROR_STAGES = setOf(
        "repo_storage_fallback",
        "repo_storage_error",
        "repo_room_error",
        "repo_room_persistence_error",
        "repo_room_disconnected",
        "repo_open_failed",
    )

    private val STREAM_KINDS = setOf("meta", "workspace", "session", "repo")
    private val CODE_PATTERN = Regex("[a-z][a-z0-9_]{0,47}")

    fun mark(stage: String, milliseconds: Long = 0) {
        if (stage !in DEBUG_STAGES) return
        val clampedMs = milliseconds.coerceIn(0, 3_600_000)
        Diagnostics.record(
            category = "runtime",
            event = "connection_mark",
            fields = buildMap {
                put("diagnosticStage", stage)
                if (clampedMs > 0L) put("elapsedMs", clampedMs.toString())
            },
        )
        if (BuildConfig.DEBUG) {
            runCatching {
                Log.d("LodyConnection", "${SystemClock.elapsedRealtime()} $stage ${clampedMs}ms")
            }
        }
    }

    fun diagnostic(
        stage: String,
        stream: String? = null,
        code: String? = null,
        extraFields: Map<String, String> = emptyMap(),
    ) {
        val isRepoError = stage in REPO_ERROR_STAGES
        val isKnownStage = isRepoError || stage in DEBUG_STAGES
        if (!isKnownStage) return
        Diagnostics.record(
            category = "runtime",
            event = "runtime_diagnostic",
            fields = buildMap {
                put("diagnosticStage", stage)
                sanitizeStreamKind(stream)?.let { put("streamKind", it) }
                sanitizeCode(code)?.let { put("syncCode", it) }
                putAll(extraFields)
            },
        )
        if (!isRepoError && !BuildConfig.DEBUG) return
        runCatching {
            val line = formatDiagnostic(
                stage = stage,
                stream = stream,
                code = code,
                elapsedMs = SystemClock.elapsedRealtime(),
            ) ?: return
            if (isRepoError) Log.w("LodyConnection", line) else Log.d("LodyConnection", line)
        }
    }

    internal fun sanitizeStreamKind(stream: String?): String? =
        stream?.takeIf { it.isNotBlank() }?.let { if (it in STREAM_KINDS) it else "machine" }

    internal fun sanitizeCode(code: String?): String? =
        code?.takeIf { CODE_PATTERN.matches(it) }

    internal fun formatDiagnostic(
        stage: String,
        stream: String? = null,
        code: String? = null,
        elapsedMs: Long = 0,
    ): String? {
        if (stage !in DEBUG_STAGES && stage !in REPO_ERROR_STAGES) return null
        val kind = sanitizeStreamKind(stream)
        val safeCode = sanitizeCode(code)
        return buildString {
            append(elapsedMs.coerceAtLeast(0))
            append(' ')
            append(stage)
            if (kind != null) append(" stream=").append(kind)
            if (safeCode != null) append(" code=").append(safeCode)
        }
    }
}
