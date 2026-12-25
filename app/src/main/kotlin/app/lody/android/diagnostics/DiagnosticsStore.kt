package app.lody.android.diagnostics

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Metadata-only environment values embedded in exported diagnostics headers. */
data class DiagnosticsEnvironment(
    val appVersion: String,
    val buildCode: String,
    val osVersion: String,
    val apiLevel: Int,
    val device: String,
    val runtimeBackend: String,
)

/**
 * Current runtime and catalog snapshot captured at export/copy time to aid diagnosing
 * stuck-syncing states. Contains only allowlisted enums, counts, and codes — never IDs or content.
 */
data class DiagnosticsLiveSnapshot(
    val runtimeBackend: String,
    val catalogPhase: String,
    val catalogFailure: String? = null,
    val cached: Boolean = false,
    val streams: Int = 0,
    val sessions: Int = 0,
    val projects: Int = 0,
    val syncedAt: Long? = null,
    val runtimePhase: String? = null,
    val runtimeGeneration: Long = 0L,
    val automaticRestarts: Int = 0,
    val recoveryReason: String? = null,
    val runtimeFailure: String? = null,
    val runtimeActive: Boolean = false,
    val workspaceMode: String? = null,
    val authVerified: Boolean = false,
) {
    fun formatLine(): String {
        val parts = mutableListOf<String>()
        parts += "backend=${DiagnosticsStore.syncCode(runtimeBackend) ?: "unknown"}"
        parts += "catalog=${DiagnosticsStore.syncCode(catalogPhase.lowercase()) ?: "unknown"}"
        DiagnosticsStore.normalizeCode(catalogFailure)?.let { parts += "catalogFailure=$it" }
        parts += "cached=$cached"
        parts += "streams=${streams.coerceAtLeast(0)}"
        parts += "sessions=${sessions.coerceAtLeast(0)}"
        parts += "projects=${projects.coerceAtLeast(0)}"
        syncedAt?.takeIf { it > 0L }?.let { parts += "syncedAt=$it" }
        runtimePhase?.let { DiagnosticsStore.syncCode(it.lowercase()) }?.let { parts += "runtime=$it" }
        parts += "gen=${runtimeGeneration.coerceAtLeast(0L)}"
        parts += "restarts=${automaticRestarts.coerceAtLeast(0)}"
        DiagnosticsStore.normalizeCode(recoveryReason)?.let { parts += "recovery=$it" }
        DiagnosticsStore.normalizeCode(runtimeFailure)?.let { parts += "runtimeFailure=$it" }
        parts += "active=$runtimeActive"
        workspaceMode?.let { DiagnosticsStore.syncCode(it.lowercase()) }?.let { parts += "mode=$it" }
        parts += "verified=$authVerified"
        return parts.joinToString(" ")
    }
}

/** Result of formatting diagnostics for clipboard copy (bounded to stay below Android's Binder limit). */
data class CopyDiagnosticsResult(
    val text: String,
    val truncated: Boolean,
    val includedRecords: Int,
    val totalRecords: Int,
)

/**
 * Local bounded JSONL diagnostics store mirroring iOS `DiagnosticsStore.swift`.
 *
 * Only strictly allowlisted structured metadata and sanitized bounded error details enter
 * diagnostics; never pass chat payloads, credentials, tokens, emails, workspace names,
 * URLs, or raw IDs.
 */
class DiagnosticsStore(
    val directory: File,
    private val process: String = PROCESS_APP,
    private val maxBytes: Int = DEFAULT_MAX_BYTES,
    private val retentionMs: Long = DEFAULT_RETENTION_MS,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val environment: () -> DiagnosticsEnvironment = { DEFAULT_ENVIRONMENT },
) {
    internal data class Entry(
        val at: Long,
        val process: String,
        val category: String,
        val event: String,
        val fields: Map<String, String>,
    )

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "lody-diagnostics").apply { isDaemon = true }
    }
    private val ioLock = ReentrantLock()
    private val dropped = AtomicInteger(0)
    private var lastPrunedMs: Long? = null

    /** Enqueues one structured diagnostic record on the background writer thread. */
    fun record(category: String, event: String, fields: Map<String, String> = emptyMap()) {
        val entry = buildEntry(category, event, fields) ?: return
        try {
            executor.execute {
                ioLock.withLock {
                    try {
                        appendLocked(entry)
                    } catch (_: Throwable) {
                        dropped.incrementAndGet()
                    }
                }
            }
        } catch (_: Throwable) {
            dropped.incrementAndGet()
        }
    }

    /**
     * Synchronously appends one record on the caller's thread.
     * Reserved for crash handlers (`UncaughtExceptionHandler`) where the process is about to die.
     */
    fun recordSync(category: String, event: String, fields: Map<String, String> = emptyMap()) {
        val entry = buildEntry(category, event, fields) ?: return
        ioLock.withLock {
            try {
                appendLocked(entry)
            } catch (_: Throwable) {
                dropped.incrementAndGet()
            }
        }
    }

    /** Waits for all previously enqueued records to reach disk. */
    fun flush(timeoutMs: Long = 5_000L) {
        try {
            executor.submit {}.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
        }
    }

    /** Counts events within [windowSeconds] (one of [VALID_RANGES]). */
    @Throws(IOException::class)
    fun count(windowSeconds: Int): Int = runSerialized {
        entriesLocked(windowSeconds).size
    }

    /** Formats the full diagnostics text for [windowSeconds]. */
    @Throws(IOException::class)
    fun exportText(
        windowSeconds: Int,
        liveSnapshot: DiagnosticsLiveSnapshot? = null,
    ): String = runSerialized {
        val records = entriesLocked(windowSeconds)
        val header = buildHeader(windowSeconds, records.size, liveSnapshot)
        buildString(header.length + records.size * 160) {
            append(header)
            for (entry in records) {
                append(encodeEntry(entry))
                append('\n')
            }
        }
    }

    /**
     * Formats diagnostics text safely bounded to [maxClipboardBytes] (UTF-8) so clipboard writes
     * never exceed Android's Binder transaction limit (`TransactionTooLargeException`).
     * When truncated, retains the header and the newest records in chronological order.
     */
    @Throws(IOException::class)
    fun copyableText(
        windowSeconds: Int,
        liveSnapshot: DiagnosticsLiveSnapshot? = null,
        maxClipboardBytes: Int = DEFAULT_MAX_CLIPBOARD_BYTES,
    ): CopyDiagnosticsResult = runSerialized {
        val records = entriesLocked(windowSeconds)
        val header = buildHeader(windowSeconds, records.size, liveSnapshot)
        val headerBytes = header.toByteArray(StandardCharsets.UTF_8).size
        val encoded = records.map { encodeEntry(it) + "\n" }
        val encodedByteSizes = encoded.map { it.toByteArray(StandardCharsets.UTF_8).size }
        val totalBytes = headerBytes + encodedByteSizes.sum()

        if (totalBytes <= maxClipboardBytes) {
            val full = buildString(header.length + encoded.sumOf { it.length }) {
                append(header)
                for (line in encoded) append(line)
            }
            return@runSerialized CopyDiagnosticsResult(
                text = full,
                truncated = false,
                includedRecords = records.size,
                totalRecords = records.size,
            )
        }

        // Reserve room for the truncation note and keep as many of the newest lines as fit.
        val maxNoteReserve = 180
        val budget = (maxClipboardBytes - headerBytes - maxNoteReserve).coerceAtLeast(0)
        val kept = ArrayDeque<String>()
        var used = 0
        for (index in encoded.lastIndex downTo 0) {
            val size = encodedByteSizes[index]
            if (used + size > budget) break
            kept.addFirst(encoded[index])
            used += size
        }
        val notice = "[Clipboard truncated: showing newest ${kept.size} of ${records.size} records; use Export Diagnostics for the full file]\n\n"
        val text = buildString(header.length + notice.length + kept.sumOf { it.length }) {
            append(header)
            append(notice)
            for (line in kept) append(line)
        }
        CopyDiagnosticsResult(
            text = text,
            truncated = true,
            includedRecords = kept.size,
            totalRecords = records.size,
        )
    }

    /** Writes a shareable `diagnostics.txt` inside `<exportRoot>/<uuid>/diagnostics.txt` and prunes exports older than 24 hours. */
    @Throws(IOException::class)
    fun exportFile(
        exportRoot: File,
        windowSeconds: Int,
        liveSnapshot: DiagnosticsLiveSnapshot? = null,
    ): File {
        val text = exportText(windowSeconds, liveSnapshot)
        if (!exportRoot.exists() && !exportRoot.mkdirs()) {
            throw IOException("Unable to create diagnostics export directory")
        }
        val staleBefore = nowMs() - EXPORT_CACHE_TTL_MS
        exportRoot.listFiles()?.forEach { child ->
            if (child.lastModified() < staleBefore) {
                child.deleteRecursively()
            }
        }
        val folder = File(exportRoot, UUID.randomUUID().toString())
        if (!folder.mkdirs()) {
            throw IOException("Unable to create diagnostics export folder")
        }
        val target = File(folder, EXPORT_FILE_NAME)
        writeAtomically(target, text.toByteArray(StandardCharsets.UTF_8))
        return target
    }

    /** Deletes all stored diagnostic files and resets counters. */
    @Throws(IOException::class)
    fun clear() = runSerialized {
        for (file in files()) {
            if (file.exists() && !file.delete()) {
                throw IOException("Unable to delete ${file.name}")
            }
        }
        lastPrunedMs = null
        dropped.set(0)
    }

    private fun <T> runSerialized(block: () -> T): T {
        val future = executor.submit(
            Callable {
                ioLock.withLock { block() }
            },
        )
        return try {
            future.get()
        } catch (error: java.util.concurrent.ExecutionException) {
            when (val cause = error.cause) {
                is IOException -> throw cause
                is IllegalArgumentException -> throw cause
                is RuntimeException -> throw cause
                else -> throw IOException("Diagnostics operation failed", cause)
            }
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("Diagnostics operation interrupted", interrupted)
        }
    }

    private fun buildEntry(category: String, event: String, fields: Map<String, String>): Entry? {
        if (!CATEGORY_PATTERN.matches(category) || !EVENT_PATTERN.matches(event)) return null
        return Entry(
            at = nowMs(),
            process = process,
            category = category,
            event = event,
            fields = sanitizeMetadata(fields),
        )
    }

    private fun files(): List<File> = listOf(File(directory, PREVIOUS_FILE), File(directory, CURRENT_FILE))

    @Throws(IOException::class)
    private fun appendLocked(entry: Entry) {
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("Unable to create diagnostics directory")
        }
        val currentNow = nowMs()
        val last = lastPrunedMs
        if (last == null || currentNow - last >= PRUNE_INTERVAL_MS) {
            pruneLocked()
            lastPrunedMs = currentNow
        }
        val payload = (encodeEntry(entry) + "\n").toByteArray(StandardCharsets.UTF_8)
        val fileLimit = (maxBytes / 2).coerceAtLeast(1)
        if (payload.size > fileLimit) {
            dropped.incrementAndGet()
            return
        }
        val (previousFile, currentFile) = files()
        val currentSize = if (currentFile.exists()) currentFile.length() else 0L
        if (currentSize + payload.size > fileLimit) {
            if (previousFile.exists()) previousFile.delete()
            if (currentFile.exists()) {
                if (!currentFile.renameTo(previousFile)) {
                    currentFile.copyTo(previousFile, overwrite = true)
                    currentFile.delete()
                }
            }
        }
        FileOutputStream(currentFile, true).use { stream ->
            stream.write(payload)
            stream.flush()
        }
    }

    @Throws(IOException::class)
    private fun readLocked(file: File): List<Entry> {
        if (!file.exists()) return emptyList()
        if (file.length() > maxBytes.toLong()) {
            throw IOException("Diagnostics file exceeds maximum size")
        }
        val raw = file.readText(StandardCharsets.UTF_8)
        if (raw.isEmpty()) return emptyList()
        val lines = raw.split('\n').filter { it.isNotEmpty() }
        val records = ArrayList<Entry>(lines.size)
        for (line in lines) {
            decodeEntry(line)?.let { records.add(it) }
        }
        if (records.size != lines.size) {
            dropped.addAndGet(lines.size - records.size)
            val repaired = buildString {
                for (record in records) {
                    append(encodeEntry(record))
                    append('\n')
                }
            }
            writeAtomically(file, repaired.toByteArray(StandardCharsets.UTF_8))
        }
        return records
    }

    @Throws(IOException::class)
    private fun pruneLocked() {
        val cutoff = nowMs() - retentionMs
        for (file in files()) {
            val records = readLocked(file)
            val kept = records.filter { it.at >= cutoff }
            if (kept.size == records.size) continue
            if (kept.isEmpty()) {
                file.delete()
            } else {
                val rewritten = buildString {
                    for (record in kept) {
                        append(encodeEntry(record))
                        append('\n')
                    }
                }
                writeAtomically(file, rewritten.toByteArray(StandardCharsets.UTF_8))
            }
        }
    }

    @Throws(IOException::class)
    private fun entriesLocked(windowSeconds: Int): List<Entry> {
        require(windowSeconds in VALID_RANGES) { "Unsupported diagnostics range: $windowSeconds" }
        val cutoff = nowMs() - windowSeconds * 1_000L
        pruneLocked()
        val records = mutableListOf<Entry>()
        for (file in files()) {
            for (entry in readLocked(file)) {
                if (entry.at >= cutoff) {
                    records.add(entry)
                }
            }
        }
        records.sortBy { it.at }
        return records
    }

    private fun buildHeader(
        windowSeconds: Int,
        recordCount: Int,
        liveSnapshot: DiagnosticsLiveSnapshot?,
    ): String {
        val env = environment()
        val now = nowMs()
        val exportedIso = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(now))
        val sinceIso = DateTimeFormatter.ISO_INSTANT.format(Instant.ofEpochMilli(now - windowSeconds * 1_000L))
        return buildString {
            append("Lody diagnostics\n")
            append("App: ").append(env.appVersion).append(" (").append(env.buildCode).append(")\n")
            append("OS: Android ").append(env.osVersion).append(" (API ").append(env.apiLevel).append(")\n")
            append("Device: ").append(env.device).append('\n')
            append("Runtime: ").append(env.runtimeBackend).append('\n')
            append("Exported: ").append(exportedIso).append('\n')
            append("Since: ").append(sinceIso).append('\n')
            append("Records: ").append(recordCount).append('\n')
            append("Records not written in this app process: ").append(dropped.get()).append('\n')
            append("Timestamps: milliseconds since 1970 (UTC)\n")
            if (liveSnapshot != null) {
                append("Current state: ").append(liveSnapshot.formatLine()).append('\n')
            }
            append('\n')
            append("Describe what happened and the approximate time when sharing this file.\n")
            append("Events are observations, not proof of delivery. Missing events have an unknown outcome.\n\n")
        }
    }

    companion object {
        const val PROCESS_APP = "app"
        const val DEFAULT_MAX_BYTES = 5 * 1024 * 1024
        const val DEFAULT_RETENTION_MS = 7L * 86_400_000L
        const val DEFAULT_MAX_CLIPBOARD_BYTES = 900_000
        const val EXPORT_FILE_NAME = "diagnostics.txt"
        val VALID_RANGES = listOf(900, 3600, 86400, 604800)

        private const val PREVIOUS_FILE = "previous.jsonl"
        private const val CURRENT_FILE = "current.jsonl"
        private const val PRUNE_INTERVAL_MS = 3_600_000L
        private const val EXPORT_CACHE_TTL_MS = 24L * 3_600_000L

        private val DEFAULT_ENVIRONMENT = DiagnosticsEnvironment(
            appVersion = "unknown",
            buildCode = "0",
            osVersion = "unknown",
            apiLevel = 0,
            device = "Android",
            runtimeBackend = "unknown",
        )

        private val CATEGORY_PATTERN = Regex("^[a-z][a-z0-9_-]{0,31}$")
        private val EVENT_PATTERN = Regex("^[a-z][a-z0-9_-]{0,47}$")
        private val HEX16_PATTERN = Regex("^[0-9a-f]{16}$")
        private val UUID_PATTERN = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
        private val CF_RAY_PATTERN = Regex("^[0-9a-f]{16,32}-[A-Z]{3}$")
        private val DIGITS_PATTERN = Regex("^[0-9]{1,16}$")
        private val BUILD_PATTERN = Regex("^[0-9.]{1,32}$")
        private val SYNC_CODE_PATTERN = Regex("^[a-z][a-z0-9_]{0,47}$")
        private val E2EE_PATH_PATTERN = Regex("^(e2ee|account)[A-Za-z]{1,40}:[A-Za-z]{1,40}$")
        private val E2EE_CODE_PATTERN = Regex("^((e2ee|convex)_[a-z_]{1,56}|http_[0-9]{3}|unauthenticated|unauthorized|credential_changed|invalid_response)$")
        private val CLASS_NAME_PATTERN = Regex("^[A-Za-z0-9_.$]{1,128}$")
        private val ERROR_NAME_PATTERN = Regex("^[A-Za-z][A-Za-z0-9_.$-]{0,63}$")
        private val STACK_PATTERN = Regex("^[A-Za-z0-9_.\\$():| ,<>-]{1,1600}$")
        private val EMBEDDED_UUID_PATTERN = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
        private val UNIX_PATH_PATTERN = Regex("(^|[\\s(\\[',:=])/[A-Za-z0-9._~+-]+/[A-Za-z0-9._~+-]+")
        private val WINDOWS_PATH_PATTERN = Regex("[A-Za-z]:\\\\")
        private val SECRET_KV_PATTERN = Regex("\\b(token|auth|authorization|secret|password|passwd|cookie|apikey|api_key|access_token|refresh_token)\\s*[:=]")

        private val ALLOWED_FAILURE_KINDS = setOf(
            "timeout", "network", "server", "local_storage", "local_crdt", "local", "unknown",
        )
        private val ALLOWED_ERROR_SOURCES = setOf(
            "fetch", "http", "auth", "local", "cursor_store", "crdt", "durability_hook",
            "payload_protection", "deadline", "snapshot_codec", "storage", "websocket", "unknown",
        )
        private val ALLOWED_ERROR_STAGES = setOf(
            "bootstrap", "catch_up", "upload", "cursor_load", "cursor_save", "cursor_delete",
            "durability_hook", "crdt_apply", "crdt_export", "payload_encode", "payload_decode",
            "initial_sync", "snapshot_decompress", "unknown",
        )
        private val ALLOWED_ERROR_OPS = setOf(
            "create", "delete", "append", "read_once", "live_ws", "live_sse", "live_long_poll",
            "head", "bucket_metadata", "append_cas", "read_backward", "bootstrap", "read_snapshot",
            "put_snapshot", "delete_snapshot", "sync", "join", "catchup", "upload", "snapshot",
            "live", "unknown",
        )

        private val ALLOWED_STAGES = setOf(
            "image_upload", "file_upload", "multipart_create", "multipart_part", "multipart_complete", "multipart_abort",
            "file_content_rpc", "file_content_response", "file_content_store", "file_content_decode",
            "quicklook_rpc", "quicklook_parse", "quicklook_response", "quicklook_prepare",
        )
        private val ALLOWED_ATTACHMENT_SERVER_CODES = setOf(
            "unauthorized", "forbidden", "not_found", "quota_exceeded", "storage_quota_exceeded",
            "payload_too_large", "file_too_large", "unsupported_media_type", "invalid_request", "bad_request",
            "rate_limited", "rate_limit_exceeded", "internal_server_error", "service_unavailable",
        )
        private val ALLOWED_MEDIA_TYPES = setOf(
            "image/png", "image/jpeg", "image/webp", "image/gif", "image/heic", "image/heif",
        )
        private val ALLOWED_OPEN_STAGES = setOf(
            "device_keys", "ledger_local", "ledger_fetch", "ledger_verify", "epoch_key",
            "unlock_local", "unlock_server", "content_token",
        )
        private val ALLOWED_SYNC_STATUSES = setOf(
            "starting", "syncing", "live", "offline", "background", "failed", "stopped", "suspended", "ready",
        )
        private val ALLOWED_CATALOG_PHASES = setOf(
            "disconnected", "connecting", "syncing", "live", "paused", "unavailable",
        )
        private val ALLOWED_STREAM_KINDS = setOf("meta", "workspace", "machine", "session", "repo", "roost", "other")
        private val ALLOWED_RUNTIME_BACKENDS = setOf("rust", "webview", "offline")
        private val ALLOWED_CONTENT_MODES = setOf("plaintext", "e2ee", "unknown")
        private val ALLOWED_E2EE_STATES = setOf("locked", "ready", "awaiting_approval", "upgrade_required", "revoked", "error", "unknown")
        private val ALLOWED_PUSH_PROVIDERS = setOf("self_hosted", "onesignal", "unavailable", "idle")
        private val ALLOWED_PERMISSIONS = setOf("notDetermined", "denied", "authorized", "granted", "provisional", "ephemeral", "unknown")
        private val ALLOWED_SOURCES = setOf("current", "stream", "notification", "deep-link", "local", "network", "foreground", "manual")
        private val ALLOWED_STATES = setOf("active", "stale", "ended", "dismissed")
        private val ALLOWED_READ_STAGES = setOf("bootstrap", "catchup", "poll")
        private val ALLOWED_REASONS = setOf(
            "start", "background", "foreground", "catalog_inactive", "create_cancelled", "toggle_off",
            "identity_missing", "identity_changed", "owner_or_toggle_rejected", "explicit_end_all",
            "workspace_changed", "native_activity_replaced", "system_ended", "system_dismissed",
            "signed_out", "wrong_account", "visible_session", "invalid_payload", "not_ready",
            "unknown_route", "no_workspace", "session_missing", "catalog_sync", "ready",
            "network_validated", "account_changed", "device_revoked", "catalog_limit",
            "grant_endpoint_changed", "runtime_suspended", "runtime_resumed",
        )
        private val ALLOWED_EXIT_REASONS = setOf(
            "crash", "crash_native", "anr", "low_memory", "excessive_resource_usage", "exit_self",
            "signaled", "freezer", "user_requested", "user_stopped", "dependency_died",
            "initialization_failure", "permission_change", "other", "unknown",
        )
        private val ALLOWED_THREAD_KINDS = setOf(
            "main", "runtime_decode", "diagnostics", "coroutine_worker", "binder", "okhttp", "webview", "other",
        )
        private val ALLOWED_BOOLEAN_KEYS = setOf(
            "hasToken", "enabled", "identified", "authorized", "current", "configured", "registered", "accepted",
            "hasView", "contractReady", "handshakeDeferred", "converted", "cached", "active", "verified",
            "foreground", "allowCachedGrant", "networkAvailable", "recoverable", "retryable",
        )
        private val ALLOWED_NUMERIC_KEYS = setOf(
            "activeCount", "unread", "serverUpdatedAt", "staleDate", "appState", "observed", "activities",
            "code", "count", "sessions", "projects", "streams", "revision", "link", "ageMs", "attempts",
            "generation", "restarts", "apiLevel", "trimLevel", "exitStatus", "importance",
        )
        private val ALLOWED_BYTES_OR_MS_KEYS = setOf(
            "requestBytes", "responseBytes", "sourceBytes", "imageBytes", "sessionBytes", "elapsedMs",
            "pssKb", "rssKb", "exitAt",
        )

        /** 16-char lowercase hex SHA-256 prefix matching iOS `DiagnosticsStore.correlation`. */
        fun correlation(value: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(StandardCharsets.UTF_8))
            val out = StringBuilder(16)
            for (i in 0 until 8) {
                val b = digest[i].toInt() and 0xFF
                out.append(HEX_CHARS[b ushr 4])
                out.append(HEX_CHARS[b and 0x0F])
            }
            return out.toString()
        }

        private const val HEX_CHARS = "0123456789abcdef"

        fun syncCode(value: String): String? = value.takeIf { SYNC_CODE_PATTERN.matches(it) }

        fun errorName(value: String): String? = value.takeIf { ERROR_NAME_PATTERN.matches(it) }

        fun errorDetail(value: String): String? {
            val bytes = value.toByteArray(StandardCharsets.UTF_8)
            if (bytes.isEmpty() || bytes.size > 200) return null
            if (!bytes.all { (it.toInt() and 0xFF) in 32..126 }) return null
            val trimmed = value.trim()
            if (trimmed.isEmpty()) return null
            val lower = trimmed.lowercase()
            val forbidden = listOf("bearer ", "basic ", "http://", "https://", "wss://", "ws://", "file://", "@")
            if (forbidden.any { lower.contains(it) }) return null
            if (trimmed.contains("eyJ")) return null
            if (EMBEDDED_UUID_PATTERN.containsMatchIn(trimmed)) return null
            if (UNIX_PATH_PATTERN.containsMatchIn(trimmed)) return null
            if (WINDOWS_PATH_PATTERN.containsMatchIn(trimmed)) return null
            if (SECRET_KV_PATTERN.containsMatchIn(lower)) return null
            return trimmed
        }

        /**
         * Normalizes a known structured internal fault code (e.g. `runtime_command_failed:not_connected`)
         * into a safe allowlisted `syncCode`. Never call on free-form error messages or user input.
         */
        fun normalizeCode(value: String?): String? {
            if (value.isNullOrBlank()) return null
            val normalized = value.trim()
                .lowercase()
                .replace(':', '_')
                .replace('-', '_')
                .replace(' ', '_')
                .take(48)
            return syncCode(normalized)
        }

        fun attachmentServerCode(value: String?): String? {
            if (value == null || value.toByteArray(StandardCharsets.UTF_8).size > 64) return null
            val code = value.lowercase().replace(' ', '_').replace('-', '_')
            return code.takeIf { it in ALLOWED_ATTACHMENT_SERVER_CODES }
        }

        fun attachmentMediaType(value: String): String =
            if (value in ALLOWED_MEDIA_TYPES) value else "other"

        internal fun sanitizeMetadata(fields: Map<String, String>): Map<String, String> {
            if (fields.isEmpty()) return emptyMap()
            val clean = LinkedHashMap<String, String>(fields.size)
            for ((key, value) in fields) {
                if (isAllowedField(key, value)) {
                    clean[key] = value
                }
            }
            return clean
        }

        private fun isAllowedField(key: String, value: String): Boolean = when (key) {
            "activity", "native", "session", "workspace", "serverErrorFingerprint" -> HEX16_PATTERN.matches(value)
            "message", "attempt", "oneSignalApp", "requestId" -> UUID_PATTERN.matches(value)
            "stage" -> value in ALLOWED_STAGES
            "httpStatus" -> value.toIntOrNull()?.let { it in 100..599 } == true
            "cfRay" -> value.toByteArray(StandardCharsets.UTF_8).size <= 36 && CF_RAY_PATTERN.matches(value)
            in ALLOWED_BYTES_OR_MS_KEYS -> DIGITS_PATTERN.matches(value)
            "sourceType", "uploadType" -> attachmentMediaType(value) == value
            "responseType" -> value in setOf("json", "html", "text", "other", "missing")
            "responseBody" -> value in setOf("empty", "too_large", "json_object", "json_other", "invalid_json")
            "serverCodeState" -> value in setOf("recognized", "unrecognized", "missing")
            "networkCode" -> value.toIntOrNull() != null
            "e2eePath" -> E2EE_PATH_PATTERN.matches(value)
            "openStage" -> value in ALLOWED_OPEN_STAGES
            "e2eeCode" -> E2EE_CODE_PATTERN.matches(value)
            "serverCode" -> attachmentServerCode(value) == value
            in ALLOWED_BOOLEAN_KEYS -> value == "true" || value == "false"
            in ALLOWED_NUMERIC_KEYS -> value.length <= 32 && value.toDoubleOrNull()?.isFinite() == true
            "build" -> BUILD_PATTERN.matches(value)
            "source" -> value in ALLOWED_SOURCES
            "state" -> value in ALLOWED_STATES
            "readStage" -> value in ALLOWED_READ_STAGES
            "syncStatus", "runtimePhase" -> value in ALLOWED_SYNC_STATUSES
            "catalogPhase" -> value in ALLOWED_CATALOG_PHASES
            "runtimeBackend" -> value in ALLOWED_RUNTIME_BACKENDS
            "contentMode" -> value in ALLOWED_CONTENT_MODES
            "e2eeState" -> value in ALLOWED_E2EE_STATES
            "pushProvider" -> value in ALLOWED_PUSH_PROVIDERS
            "syncCode", "runtimeReason", "diagnosticStage", "fileErrorCode", "failureCode", "authCode", "originalCode" -> syncCode(value) == value
            "failureKind" -> value in ALLOWED_FAILURE_KINDS
            "errorSource" -> value in ALLOWED_ERROR_SOURCES
            "errorStage" -> value in ALLOWED_ERROR_STAGES
            "errorOp" -> value in ALLOWED_ERROR_OPS
            "errorName" -> errorName(value) == value
            "errorDetail" -> errorDetail(value) == value
            "streamKind" -> value in ALLOWED_STREAM_KINDS
            "permission" -> value in ALLOWED_PERMISSIONS
            "reason" -> value in ALLOWED_REASONS
            "exitReason" -> value in ALLOWED_EXIT_REASONS
            "exceptionClass", "causeClass" -> CLASS_NAME_PATTERN.matches(value)
            "threadKind" -> value in ALLOWED_THREAD_KINDS
            "stack" -> STACK_PATTERN.matches(value)
            else -> false
        }

        internal fun encodeEntry(entry: Entry): String {
            val sb = StringBuilder(160)
            sb.append("{\"at\":").append(entry.at)
            sb.append(",\"category\":").append(JSONObject.quote(entry.category))
            sb.append(",\"event\":").append(JSONObject.quote(entry.event))
            sb.append(",\"fields\":{")
            val sortedKeys = entry.fields.keys.sorted()
            for (i in sortedKeys.indices) {
                if (i > 0) sb.append(',')
                val key = sortedKeys[i]
                sb.append(JSONObject.quote(key)).append(':').append(JSONObject.quote(entry.fields.getValue(key)))
            }
            sb.append("},\"process\":").append(JSONObject.quote(entry.process)).append('}')
            return sb.toString()
        }

        internal fun decodeEntry(line: String): Entry? = try {
            val json = JSONObject(line)
            val at = json.getLong("at")
            val process = json.getString("process")
            val category = json.getString("category")
            val event = json.getString("event")
            val fieldsObj = json.getJSONObject("fields")
            val fields = LinkedHashMap<String, String>()
            val keys = fieldsObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = fieldsObj.opt(k) as? String ?: return null
                fields[k] = v
            }
            Entry(at = at, process = process, category = category, event = event, fields = fields)
        } catch (_: Throwable) {
            null
        }

        @Throws(IOException::class)
        private fun writeAtomically(target: File, bytes: ByteArray) {
            val parent = target.parentFile
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw IOException("Unable to create parent directory for ${target.name}")
            }
            val tmp = File(parent, "${target.name}.${UUID.randomUUID()}.tmp")
            try {
                FileOutputStream(tmp).use { stream ->
                    stream.write(bytes)
                    stream.fd.sync()
                }
                if (!tmp.renameTo(target)) {
                    if (target.exists()) target.delete()
                    if (!tmp.renameTo(target)) {
                        tmp.copyTo(target, overwrite = true)
                        tmp.delete()
                    }
                }
            } catch (error: Throwable) {
                tmp.delete()
                throw if (error is IOException) error else IOException("Failed writing ${target.name}", error)
            }
        }
    }
}
