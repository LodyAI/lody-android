package app.lody.android.today

import android.content.Context
import app.lody.android.BackendEnvironment
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

/**
 * Plaintext-only, generation-fenced local Loro snapshot cache for Today pages.
 * Mirrors iOS `LocalStore` Today snapshot persistence:
 * - Scoped by endpoint suffix, account, workspace, owner userId and date.
 * - Generation counter increments on clear/logout so stale in-flight writes never resurrect data.
 * - Bounded per page (12 MiB encoded) and capped at [MAX_CACHED_PAGES] recent files.
 */
interface TodaySnapshotStore {
    val generation: Long
    suspend fun read(scope: RuntimeScope, ownerUserId: String, date: String): String?
    suspend fun write(scope: RuntimeScope, ownerUserId: String, date: String, snapshotBase64: String, generation: Long)
    suspend fun listDates(scope: RuntimeScope, ownerUserId: String): List<String>
    suspend fun clear()
}

internal class AtomicTodaySnapshotStore(
    private val directory: File,
    private val isPlaintext: (String) -> Boolean,
) : TodaySnapshotStore {
    constructor(context: Context, isPlaintext: (String) -> Boolean) : this(
        File(context.noBackupFilesDir, "today-snapshots" + BackendEnvironment.storageSuffix),
        isPlaintext,
    )

    private val mutex = Mutex()
    private val currentGeneration = AtomicLong(1L)
    override val generation: Long get() = currentGeneration.get()

    private fun pageFile(scope: RuntimeScope, ownerUserId: String, date: String): File {
        val key = "${scope.accountId}\u0000${scope.workspaceId}\u0000$ownerUserId\u0000$date"
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        return File(directory, "today-" + digest.joinToString("") { "%02x".format(it) } + ".json")
    }

    override suspend fun read(scope: RuntimeScope, ownerUserId: String, date: String): String? =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                if (!isPlaintext(scope.workspaceId) || !TodayDateHelper.isValidDate(date)) return@withContext null
                val file = pageFile(scope, ownerUserId, date)
                if (!file.isFile) return@withContext null
                try {
                    val data = file.inputStream().use { stream ->
                        require(stream.channel.size() in 1..MAX_FILE_BYTES)
                        JSONObject(stream.readBytes().toString(Charsets.UTF_8))
                    }
                    require(data.optInt("version") == 1)
                    require(data.optString("account") == scope.accountId)
                    require(data.optString("workspace") == scope.workspaceId)
                    require(data.optString("owner") == ownerUserId)
                    require(data.optString("date") == date)
                    data.optString("snapshotBase64").takeIf { it.isNotEmpty() }
                } catch (_: Exception) {
                    file.delete()
                    null
                }
            }
        }

    override suspend fun write(
        scope: RuntimeScope,
        ownerUserId: String,
        date: String,
        snapshotBase64: String,
        generation: Long,
    ) {
        if (snapshotBase64.isEmpty() || !TodayDateHelper.isValidDate(date)) return
        mutex.withLock {
            withContext(Dispatchers.IO) {
                if (generation != currentGeneration.get()) return@withContext
                if (!isPlaintext(scope.workspaceId)) return@withContext
                val payload = JSONObject()
                    .put("version", 1)
                    .put("account", scope.accountId)
                    .put("workspace", scope.workspaceId)
                    .put("owner", ownerUserId)
                    .put("date", date)
                    .put("snapshotBase64", snapshotBase64)
                val bytes = payload.toString().toByteArray(Charsets.UTF_8)
                if (bytes.size > MAX_FILE_BYTES) return@withContext
                if (!directory.isDirectory && !directory.mkdirs()) return@withContext
                val target = pageFile(scope, ownerUserId, date)
                val tmp = File(directory, target.name + ".tmp")
                try {
                    FileOutputStream(tmp).use { output ->
                        output.write(bytes)
                        output.fd.sync()
                    }
                    try {
                        Files.move(
                            tmp.toPath(),
                            target.toPath(),
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE,
                        )
                    } catch (_: AtomicMoveNotSupportedException) {
                        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                } catch (_: Exception) {
                    tmp.delete()
                    return@withContext
                }
                directory.listFiles()
                    ?.filter { it.name.startsWith("today-") && it.name.endsWith(".json") }
                    ?.sortedByDescending { it.lastModified() }
                    ?.drop(MAX_CACHED_PAGES)
                    ?.forEach { it.delete() }
            }
        }
    }

    override suspend fun listDates(scope: RuntimeScope, ownerUserId: String): List<String> =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                if (!isPlaintext(scope.workspaceId) || !directory.isDirectory) return@withContext emptyList()
                val dates = HashSet<String>()
                directory.listFiles()
                    ?.filter { it.name.startsWith("today-") && it.name.endsWith(".json") }
                    ?.forEach { file ->
                        try {
                            val data = file.inputStream().use { stream ->
                                if (stream.channel.size() !in 1..MAX_FILE_BYTES) return@use null
                                JSONObject(stream.readBytes().toString(Charsets.UTF_8))
                            } ?: return@forEach
                            if (data.optInt("version") == 1 &&
                                data.optString("account") == scope.accountId &&
                                data.optString("workspace") == scope.workspaceId &&
                                data.optString("owner") == ownerUserId
                            ) {
                                val d = data.optString("date")
                                if (TodayDateHelper.isValidDate(d)) dates.add(d)
                            }
                        } catch (_: Exception) {
                            // Ignore corrupt entries; read() will clean up.
                        }
                    }
                dates.sortedDescending()
            }
        }

    override suspend fun clear() {
        currentGeneration.incrementAndGet()
        mutex.withLock {
            withContext(Dispatchers.IO) {
                if (directory.exists()) directory.deleteRecursively()
                Unit
            }
        }
    }

    companion object {
        private const val MAX_FILE_BYTES = 12L * 1024 * 1024 // base64 overhead over 8 MiB snapshot
        private const val MAX_CACHED_PAGES = 64
    }
}
