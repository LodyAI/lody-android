package app.lody.android.catalog

import android.database.sqlite.SQLiteDatabase
import app.lody.android.runtime.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.IdentityHashMap

/** One writer on the store's IO queue. Copy runs reuse immutable objects, including
 * across skipped revisions. Only a successful commit advances this row index. */
internal class CatalogDatabase(val file: File) {
    private var committed = IdentityHashMap<Any, Long>()
    private var metadata: CatalogSnapshot? = null

    fun write(scope: RuntimeScope, saved: SavedCatalog) = SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
        db.setMaximumSize(MAX_BYTES)
        db.execSQL("CREATE TABLE IF NOT EXISTS catalog (id INTEGER PRIMARY KEY, value TEXT NOT NULL)")
        val snapshot = saved.snapshot
        val layout = snapshot.copy(revision = 0, projects = emptyList(), sessions = emptyList(), agentUsage = emptyMap(),
            statusView = snapshot.statusView?.copy(nowMs = 0))
        val meta = metadata?.takeIf { it == layout } ?: layout
        val next = IdentityHashMap<Any, Long>()
        db.beginTransaction()
        try {
            // A new writer has no copy identities. Replace the old baseline atomically.
            if (committed.isEmpty()) db.execSQL("DELETE FROM catalog")
            db.compileStatement("INSERT INTO catalog(value) VALUES (?)").use { insert ->
                fun row(value: Any, encode: () -> JSONObject): Long {
                    val id = committed[value] ?: run {
                        insert.bindString(1, encode().toString())
                        insert.executeInsert()
                    }
                    next[value] = id
                    return id
                }
                val header = JSONObject().put("account", scope.accountId).put("workspace", scope.workspaceId)
                    .put("revision", snapshot.revision).put("syncedAt", saved.syncedAt)
                    .put("nowMs", snapshot.statusView?.nowMs).put("metadata", row(meta) { encodeMetadata(meta) })
                    .put("projects", JSONArray(snapshot.projects.map { row(it) { encodeProject(it) } }))
                    .put("sessions", JSONArray(snapshot.sessions.map { row(it) { encodeSession(it) } }))
                db.execSQL("INSERT OR REPLACE INTO catalog VALUES (0, ?)", arrayOf(header.toString()))
            }
            db.compileStatement("DELETE FROM catalog WHERE id = ?").use { delete ->
                for ((value, id) in committed) if (!next.containsKey(value)) {
                    delete.bindLong(1, id)
                    delete.executeUpdateDelete()
                }
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        committed = next
        metadata = meta
    }

    private fun encodeProject(project: CatalogProject) = CatalogJson.putProject(
        JSONObject().put("id", project.id).put("machineId", project.machineId)
            .put("name", project.name).put("rootPath", project.rootPath), project,
    )

    private fun encodeSession(session: CatalogSession) = CatalogJson.putSession(
        JSONObject().put("id", session.id).put("machineId", session.machineId).put("projectId", session.projectId)
            .put("title", session.title).put("status", session.status).put("archived", session.archived)
            .put("pinned", session.pinned).put("createdAt", session.createdAt), session,
    )

    private fun encodeMetadata(snapshot: CatalogSnapshot) =
        JSONObject().put("machineIds", JSONArray(snapshot.machineIds))
            .put("machineNames", JSONObject(snapshot.machineNames))
            .put("machineOs", JSONObject(snapshot.machineOs))
            .put("machineSimulators", JSONObject(snapshot.machineSimulators))
            .put("machineEmulators", JSONObject(snapshot.machineEmulators))
            .put("machineCapabilities", CatalogJson.putMachineCapabilities(snapshot.machineCapabilities))
            .put("pinSections", StatusViewJson.putPinSections(snapshot.pinSections))
            .apply { snapshot.statusView?.let { put("statusView", StatusViewJson.putStatusView(it)) } }

    companion object {
        const val MAX_BYTES = 64L * 1024 * 1024

        fun read(file: File, scope: RuntimeScope): SavedCatalog = SQLiteDatabase.openDatabase(
            file.path, null, SQLiteDatabase.OPEN_READONLY,
        ).use { db ->
            db.compileStatement("SELECT value FROM catalog WHERE id = ?").use { query ->
                fun row(id: Long): JSONObject {
                    query.bindLong(1, id)
                    return JSONObject(query.simpleQueryForString())
                }
                val header = row(0)
                val meta = row(header.getLong("metadata"))
                meta.optJSONObject("statusView")?.put("nowMs", header.optLong("nowMs"))
                decode(header, meta, scope) { array, index -> row(array.getLong(index)) }
            }
        }

        // Existing installs can still launch offline before their first confirmed SQLite write.
        fun legacy(data: JSONObject, scope: RuntimeScope) =
            decode(data, data.put("machineIds", data.getJSONArray("machines")), scope, JSONArray::getJSONObject)

        private fun decode(header: JSONObject, meta: JSONObject, scope: RuntimeScope,
                           row: (JSONArray, Int) -> JSONObject): SavedCatalog {
            require(header.getString("account") == scope.accountId && header.getString("workspace") == scope.workspaceId)
            fun <T> rows(key: String, parse: (JSONObject) -> T): List<T> {
                val array = header.getJSONArray(key)
                return List(array.length()) { parse(row(array, it)) }
            }
            return SavedCatalog(RuntimeProtocol.catalogSnapshot(header.getLong("revision"), meta,
                rows("projects", RuntimeProtocol::catalogProject), rows("sessions", RuntimeProtocol::catalogSession)),
                header.getLong("syncedAt"))
        }
    }
}
