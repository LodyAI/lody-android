package app.lody.android.runtime

import app.lody.android.today.TodayAppendResult
import app.lody.android.today.TodayBreadcrumbItem
import app.lody.android.today.TodayCommandInput
import app.lody.android.today.TodayCommandOutcome
import app.lody.android.today.TodayExtractOutput
import app.lody.android.today.TodayFocusTarget
import app.lody.android.today.TodayMentionRef
import app.lody.android.today.TodayNodeRow
import app.lody.android.today.TodayPageModel
import app.lody.android.today.TodaySubtreeModel
import app.lody.android.today.TodaySyncStatus
import app.lody.android.today.TodayTodo
import org.json.JSONArray
import org.json.JSONObject

/** Decode/encode Today runtime payloads at the bridge boundary; UI never handles org.json. */
internal object TodayJson {
    fun listDates(json: JSONObject): List<String> {
        val arr = json.optJSONArray("dates") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { (arr.opt(it) as? String)?.takeIf { d -> d.isNotBlank() } }
    }

    fun page(json: JSONObject): TodayPageModel = TodayPageModel(
        workspaceId = json.getString("workspaceId"),
        userId = json.getString("userId"),
        date = json.getString("date"),
        visible = rows(json.optJSONArray("visible")),
        isEmpty = json.optBoolean("isEmpty", true),
        canUndo = json.optBoolean("canUndo", false),
        canRedo = json.optBoolean("canRedo", false),
        syncState = TodaySyncStatus.fromWire(json.optString("syncState")),
        revision = json.optInt("revision", 0),
        focusIntent = focusIntent(json.optJSONObject("focusIntent")),
        snapshotBase64 = (json.opt("snapshotBase64") as? String)?.takeIf { it.isNotEmpty() },
    )

    fun subtree(json: JSONObject): TodaySubtreeModel = TodaySubtreeModel(
        workspaceId = json.getString("workspaceId"),
        userId = json.getString("userId"),
        date = json.getString("date"),
        rootId = json.getString("rootId"),
        exists = json.optBoolean("exists", false),
        root = json.optJSONObject("root")?.let(::row),
        breadcrumbs = breadcrumbs(json.optJSONArray("breadcrumbs")),
        visible = rows(json.optJSONArray("visible")),
        isEmpty = json.optBoolean("isEmpty", true),
        canUndo = json.optBoolean("canUndo", false),
        canRedo = json.optBoolean("canRedo", false),
        syncState = TodaySyncStatus.fromWire(json.optString("syncState")),
        revision = json.optInt("revision", 0),
    )

    fun commandOutcome(json: JSONObject): TodayCommandOutcome = TodayCommandOutcome(
        changed = json.optBoolean("changed", false),
        page = page(json.getJSONObject("page")),
    )

    fun extract(json: JSONObject): TodayExtractOutput = TodayExtractOutput(
        fragmentsJson = json.optString("fragmentsJson", "[]"),
        markdown = json.optString("markdown", ""),
        markdownWithAncestors = (json.opt("markdownWithAncestors") as? String)?.takeIf { it.isNotEmpty() },
    )

    fun appendResult(json: JSONObject): TodayAppendResult = TodayAppendResult(
        nodeId = json.getString("nodeId"),
        snapshotBase64 = (json.opt("snapshotBase64") as? String)?.takeIf { it.isNotEmpty() },
    )

    fun encodeCommand(command: TodayCommandInput): JSONObject = when (command) {
        is TodayCommandInput.SetSelection -> JSONObject().put("type", "setSelection").apply {
            command.nodeId?.let { put("nodeId", it) }
            command.anchor?.let { put("anchor", it) }
            command.focus?.let { put("focus", it) }
            command.blockSelect?.let { put("blockSelect", JSONArray(it)) }
        }
        is TodayCommandInput.EditText -> JSONObject().put("type", "editText")
            .put("nodeId", command.nodeId)
            .put("text", command.text)
            .put("mentions", encodeMentions(command.mentions))
            .apply { command.caretOffset?.let { put("caretOffset", it) } }
        is TodayCommandInput.InsertFirst -> JSONObject().put("type", "insertFirst").apply {
            command.text?.let { put("text", it) }
            command.parentId?.let { put("parentId", it) }
        }
        is TodayCommandInput.Split -> JSONObject().put("type", "split")
            .put("nodeId", command.nodeId)
            .put("offset", command.offset)
            .apply { command.intoChildren?.let { put("intoChildren", it) } }
        is TodayCommandInput.EnterOnEmpty -> JSONObject().put("type", "enterOnEmpty")
            .put("nodeId", command.nodeId)
            .apply { command.within?.let { put("within", it) } }
        is TodayCommandInput.MergeWithPrevious -> JSONObject().put("type", "mergeWithPrevious")
            .put("nodeId", command.nodeId)
            .apply { command.within?.let { put("within", it) } }
        is TodayCommandInput.MergeWithNext -> JSONObject().put("type", "mergeWithNext")
            .put("nodeId", command.nodeId)
            .apply { command.within?.let { put("within", it) } }
        is TodayCommandInput.Indent -> JSONObject().put("type", "indent")
            .put("ids", JSONArray(command.ids))
        is TodayCommandInput.Outdent -> JSONObject().put("type", "outdent")
            .put("ids", JSONArray(command.ids))
            .apply { command.within?.let { put("within", it) } }
        is TodayCommandInput.MoveUp -> JSONObject().put("type", "moveUp")
            .put("ids", JSONArray(command.ids))
        is TodayCommandInput.MoveDown -> JSONObject().put("type", "moveDown")
            .put("ids", JSONArray(command.ids))
        is TodayCommandInput.MoveTo -> JSONObject().put("type", "moveTo")
            .put("ids", JSONArray(command.ids))
            .put("parentId", command.parentId ?: JSONObject.NULL)
            .put("index", command.index)
        is TodayCommandInput.CycleTodo -> JSONObject().put("type", "cycleTodo")
            .put("ids", JSONArray(command.ids))
        is TodayCommandInput.SetTodo -> JSONObject().put("type", "setTodo")
            .put("ids", JSONArray(command.ids))
            .put("state", command.state)
        is TodayCommandInput.SetCollapsed -> JSONObject().put("type", "setCollapsed")
            .put("nodeId", command.nodeId)
            .put("collapsed", command.collapsed)
        is TodayCommandInput.DeleteNodes -> JSONObject().put("type", "deleteNodes")
            .put("ids", JSONArray(command.ids))
            .apply { command.within?.let { put("within", it) } }
        is TodayCommandInput.InsertMention -> JSONObject().put("type", "insertMention")
            .put("nodeId", command.nodeId)
            .put("offset", command.offset)
            .put("deleteCount", command.deleteCount)
            .put("kind", command.kind)
            .put("id", command.id)
        is TodayCommandInput.InsertMentionNode -> JSONObject().put("type", "insertMentionNode")
            .put("parentId", command.parentId ?: JSONObject.NULL)
            .put("index", command.index)
            .put("kind", command.kind)
            .put("id", command.id)
        is TodayCommandInput.ConvertToMention -> JSONObject().put("type", "convertToMention")
            .put("nodeId", command.nodeId)
            .put("kind", command.kind)
            .put("id", command.id)
            .put("expectedText", command.expectedText)
            .put("expectedMentions", encodeMentions(command.expectedMentions))
        is TodayCommandInput.PasteText -> JSONObject().put("type", "pasteText")
            .put("positionKind", command.positionKind.wire)
            .put("text", command.text)
            .apply {
                command.nodeId?.let { put("nodeId", it) }
                command.offset?.let { put("offset", it) }
            }
        is TodayCommandInput.PasteFragments -> JSONObject().put("type", "pasteFragments")
            .put("positionKind", command.positionKind.wire)
            .put("fragmentsJson", command.fragmentsJson)
            .apply {
                command.nodeId?.let { put("nodeId", it) }
                command.offset?.let { put("offset", it) }
            }
        TodayCommandInput.Undo -> JSONObject().put("type", "undo")
        TodayCommandInput.Redo -> JSONObject().put("type", "redo")
    }

    private fun encodeMentions(mentions: List<TodayMentionRef>): JSONArray = JSONArray().apply {
        mentions.forEach { m ->
            put(JSONObject().put("start", m.start).put("kind", m.kind).put("id", m.id))
        }
    }

    private fun rows(array: JSONArray?): List<TodayNodeRow> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let(::row) }
    }

    private fun row(json: JSONObject): TodayNodeRow = TodayNodeRow(
        id = json.getString("id"),
        parentId = if (json.isNull("parentId")) null else json.optString("parentId").ifBlank { null },
        depth = json.optInt("depth", 0).coerceAtLeast(0),
        text = json.optString("text", ""),
        mentions = mentions(json.optJSONArray("mentions")),
        collapsed = json.optBoolean("collapsed", false),
        hasChildren = json.optBoolean("hasChildren", false),
        descendantCount = json.optInt("descendantCount", 0).coerceAtLeast(0),
        todo = TodayTodo.fromWire(json.opt("todo") as? String),
    )

    private fun mentions(array: JSONArray?): List<TodayMentionRef> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val obj = array.optJSONObject(index) ?: return@mapNotNull null
            TodayMentionRef(
                start = obj.optInt("start", 0).coerceAtLeast(0),
                kind = obj.optString("kind", ""),
                id = obj.optString("id", ""),
            )
        }
    }

    private fun breadcrumbs(array: JSONArray?): List<TodayBreadcrumbItem> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { index ->
            val obj = array.optJSONObject(index) ?: return@mapNotNull null
            val id = obj.optString("id").ifBlank { return@mapNotNull null }
            TodayBreadcrumbItem(
                id = id,
                text = obj.optString("text", ""),
                mentions = mentions(obj.optJSONArray("mentions")),
            )
        }
    }

    private fun focusIntent(json: JSONObject?): TodayFocusTarget? {
        if (json == null) return null
        return when (json.optString("kind")) {
            "caret" -> {
                val nodeId = json.optString("nodeId").ifBlank { return null }
                val offset = (json.opt("offset") as? Number)?.toInt()?.coerceAtLeast(0)
                TodayFocusTarget.Caret(nodeId, offset, json.optBoolean("toEnd", false))
            }
            "blockSelect" -> {
                val arr = json.optJSONArray("nodeIds") ?: JSONArray()
                val ids = (0 until arr.length()).mapNotNull { (arr.opt(it) as? String)?.takeIf { s -> s.isNotBlank() } }
                TodayFocusTarget.BlockSelect(ids)
            }
            else -> null
        }
    }
}
