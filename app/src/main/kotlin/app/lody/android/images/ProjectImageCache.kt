package app.lody.android.images

/**
 * Process-local stale-while-revalidate store for images previewed from a session's computer.
 *
 * A project-file image arrives through the runtime's `readFile` as base64, not as a URL a Coil
 * fetcher could own, so this cache keeps the last decoded [bytes] by account/workspace/session/path.
 * Reopening the same path hands those bytes to Coil under the same [key][CachedProjectImage.version]
 * so its decoded bitmap is drawn immediately, while the caller silently re-reads the computer's
 * file and replaces an entry only when [bytes] actually changed. Nothing is persisted: [clear] runs
 * with the shared image caches on logout, account switch, revocation, workspace removal and
 * `PLAINTEXT -> E2EE` degradation.
 */
internal data class CachedProjectImage(val bytes: ByteArray, val version: Long)

internal class ProjectImageCache(private val maxBytes: Long = DEFAULT_MAX_BYTES) {
    private val entries = LinkedHashMap<String, CachedProjectImage>(8, 0.75f, true)
    private var totalBytes = 0L

    // Monotonic across entries and clears: an evicted entry must never hand a changed file the
    // Coil memory key of an older bitmap that is still resident.
    private var nextVersion = 0L

    @Synchronized
    fun get(key: String): CachedProjectImage? = entries[key]

    /**
     * Returns the cached image for [key], or replaces it when [bytes] differ. Identical bytes keep
     * the existing entry and version, so a background refresh with no change does not touch Coil's
     * memory cache.
     */
    @Synchronized
    fun store(key: String, bytes: ByteArray): CachedProjectImage {
        val existing = entries[key]
        if (existing != null && existing.bytes.contentEquals(bytes)) return existing
        existing?.let {
            entries.remove(key)
            totalBytes -= it.bytes.size
        }
        val entry = CachedProjectImage(bytes, ++nextVersion)
        entries[key] = entry
        totalBytes += bytes.size
        trim(keepKey = key)
        return entry
    }

    private fun trim(keepKey: String) {
        if (totalBytes <= maxBytes) return
        val iterator = entries.entries.iterator()
        while (totalBytes > maxBytes && entries.size > 1 && iterator.hasNext()) {
            val eldest = iterator.next()
            // An image larger than the whole budget still previews; only newer entries evict it.
            if (eldest.key == keepKey) continue
            iterator.remove()
            totalBytes -= eldest.value.bytes.size
        }
    }

    @Synchronized
    fun clear() {
        entries.clear()
        totalBytes = 0L
    }

    companion object {
        const val DEFAULT_MAX_BYTES = 16L * 1024 * 1024

        val shared = ProjectImageCache()

        /** The account/workspace/session part of a preview key; NUL cannot occur in a file path. */
        fun keyPrefix(accountId: String, workspaceId: String, sessionId: String): String =
            "$accountId\u0000$workspaceId\u0000$sessionId\u0000"
    }
}
