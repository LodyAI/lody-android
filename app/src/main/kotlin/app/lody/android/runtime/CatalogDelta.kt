package app.lody.android.runtime

import app.lody.android.runtime.RuntimeProtocol.nonnegative
import org.json.JSONArray
import org.json.JSONObject
import java.util.BitSet

/** Confined to one generation's serial bridge decoder. Copy runs only read the confirmed revision. */
internal class CatalogDelta {
    private class Table<T>(private val old: List<T>, private val decode: (String) -> T) {
        private val used = BitSet()
        private var staged: MutableList<T>? = null
        val changed get() = staged != null
        val result: List<T> get() = staged ?: old

        fun append(runs: JSONArray) {
            val rows = staged ?: ArrayList<T>().also { staged = it }
            for (index in 0 until runs.length()) {
                val run = runs.getJSONObject(index)
                if (run.getString("type") == "insert") {
                    require(!run.has("source") && !run.has("count"))
                    val inserted = run.getJSONArray("rows")
                    require(inserted.length() > 0)
                    for (i in 0 until inserted.length()) rows.add(decode(inserted.get(i) as String))
                } else {
                    require(run.getString("type") == "copy" && !run.has("rows"))
                    val start = run.get("source") as Int
                    val count = run.get("count") as Int
                    require(start >= 0 && count > 0 && start <= old.size - count)
                    val end = start + count
                    require(used.nextSetBit(start) !in start until end)
                    used.set(start, end)
                    rows.addAll(old.subList(start, end))
                }
            }
        }
    }

    // A copy always takes both decoded rows and metadata fragments from the same revision.
    private class Baseline(val snapshot: CatalogSnapshot, val metadata: List<String>)

    private class Batch(val revision: Long, val total: Int, previous: Baseline?, val nowMs: Long?) {
        val old = previous?.snapshot
        val base = old?.revision ?: 0L
        var index = 0
        var characters = 0L
        val projects = Table(old?.projects.orEmpty()) { CatalogJson.project(JSONObject(it)) }
        val sessions = Table(old?.sessions.orEmpty()) { CatalogJson.session(JSONObject(it)) }
        val fields = Table(previous?.metadata.orEmpty()) { it }
    }

    sealed interface Result {
        data class Started(val revision: Long) : Result
        data class Committed(val snapshot: CatalogSnapshot?, val synced: RuntimeEvent.Synced) : Result
        data object Gap : Result
        data object Limit : Result
    }

    private var rejected: Long? = null
    private var confirmed: Baseline? = null
    private var batch: Batch? = null

    fun expire(revision: Long) { if (batch?.revision == revision) batch = null }

    // No partial rows escape. A rejected revision cannot turn a later synced into success.
    fun receive(frame: JSONObject, characters: Int): Result? {
        return try {
            val revision = frame.nonnegative("revision")
            if (revision == rejected) return null
            when (frame.getString("type")) {
                "catalogDelta" -> append(frame, revision, characters)
                "synced" -> {
                    val synced = RuntimeProtocol.synced(frame)
                    Result.Committed(commit(synced.revision), synced)
                }
                else -> error("invalid_catalog_event")
            }
        } catch (_: Exception) {
            batch = null
            Result.Gap
        }
    }

    private fun append(frame: JSONObject, revision: Long, characters: Int): Result? {
        val base = frame.nonnegative("baseRevision")
        val index = frame.get("index") as Int
        val total = frame.get("total") as Int
        require(total in 1..4096 && index in 0 until total)
        if (index == 0) {
            val previous = confirmed?.takeIf { base != 0L }
            require(revision > (confirmed?.snapshot?.revision ?: 0))
            require(base == 0L || (previous?.snapshot?.revision == base && revision == base + 1))
            rejected = null
            batch = Batch(revision, total, previous, (frame.opt("nowMs") as? Number)?.toLong())
        }
        val current = requireNotNull(batch)
        require(current.index == index && current.total == total && current.base == base && current.revision == revision)
        current.characters += characters
        if (current.characters > 64L * 1024 * 1024) {
            batch = null
            rejected = revision
            return Result.Limit
        }
        val runs = frame.getJSONArray("runs")
        when (frame.getString("table")) {
            "projects" -> current.projects.append(runs)
            "sessions" -> current.sessions.append(runs)
            "metadata" -> current.fields.append(runs)
            else -> error("unknown_catalog_table")
        }
        current.index++
        return if (index == 0) Result.Started(revision) else null
    }

    private fun commit(revision: Long): CatalogSnapshot? {
        val current = batch
        batch = null
        if (current == null) {
            require(confirmed?.snapshot?.revision == revision)
            return null
        }
        require(current.index == current.total && current.revision == revision)
        require(current.base != 0L || (current.fields.changed && current.projects.changed && current.sessions.changed))
        val projects = current.projects.result
        val sessions = current.sessions.result
        val snapshot = if (current.fields.changed) {
            val fields = JSONObject(current.fields.result.joinToString(""))
            CatalogJson.snapshot(revision, fields, projects, sessions)
        } else {
            requireNotNull(current.old).copy(revision = revision, projects = projects, sessions = sessions)
        }
        val nowMs = current.nowMs
        val next = if (nowMs != null && snapshot.statusView != null) {
            snapshot.copy(statusView = snapshot.statusView.copy(nowMs = nowMs))
        } else snapshot
        confirmed = Baseline(next, current.fields.result)
        return next
    }
}
