package app.lody.android.runtime

import org.json.JSONArray
import org.json.JSONObject

/** Display projection of durable operation receipts; never used to drive execution. */
data class OperationEvent(
    val id: String,
    val creates: Boolean,
    val cards: List<OperationCard> = emptyList(),
    val outcome: String? = null,
    val error: String? = null,
    val memberCount: Int? = null,
    val deliveryUnknown: Boolean = false,
    /** Live progress of messages sent to existing Sessions; their replies arrive in a later receipt. */
    val sentMessages: Boolean = false,
    /** True when projected from `operation_completion` or `operation_completion_batch` (hidden in Bot streams). */
    val isCompletion: Boolean = false,
)
data class OperationCard(
    val sessionId: String?,
    val label: String?,
    val status: String,
    val detail: String?,
    val reply: String? = null,
    val replyTruncated: Boolean = false,
    val sourceEntryId: String? = null,
)

/** Decodes the shared runtime's OperationPresentation, which owns receipt visibility. */
internal object OperationEvents {
    fun parse(item: JSONObject): List<OperationEvent> {
        val itemType = item.optString("type")
        if (itemType !in setOf("operation_progress", "operation_completion", "operation_completion_batch")) return emptyList()
        val isCompletion = itemType != "operation_progress"
        val presentation = item.optJSONObject("operation") ?: return emptyList()
        val id = item.optString("itemId")
        val notices = presentation.optJSONArray("notices").objects().mapIndexedNotNull { index, notice ->
            val kind = notice.optString("kind")
            when (kind) {
                "batch", "batchUnknown" -> OperationEvent("$id:notice:$index", false,
                    memberCount = notice.optInt("count"), deliveryUnknown = kind == "batchUnknown", isCompletion = isCompletion)
                "failed", "cancelled", "partial" -> OperationEvent("$id:notice:$index", false,
                    outcome = kind, error = notice.text("detail"), isCompletion = isCompletion)
                else -> null
            }
        }
        val cards = presentation.optJSONArray("cards").objects()
            .filter { it.optString("kind") in setOf("created", "reply") }
            .groupBy { it.optString("kind") }
            .mapNotNull { (kind, values) ->
                val decoded = values.mapNotNull { value ->
                    val target = value.text("sessionId") ?: return@mapNotNull null
                    val status = value.optString("status")
                    if (status !in setOf("created", "running", "succeeded", "failed", "cancelled")) return@mapNotNull null
                    OperationCard(target, value.text("label"), status, value.text("detail"), value.text("reply"), value.optBoolean("replyTruncated", false))
                }
                if (decoded.isEmpty()) null else OperationEvent(
                    "$id:$kind", kind == "created", decoded,
                    sentMessages = kind == "reply" && itemType == "operation_progress",
                    isCompletion = isCompletion,
                )
            }
        return notices + cards
    }
    private fun JSONObject.text(key: String) = (opt(key) as? String)?.takeIf { it.isNotBlank() }
    private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
}
