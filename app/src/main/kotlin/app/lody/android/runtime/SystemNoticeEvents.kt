package app.lody.android.runtime

import org.json.JSONObject

/**
 * Web's system rows other than operations and proposals (`SystemNoticeView`,
 * `WorktreeScriptNoticeView`), as the shared runtime summarizes them. Unknown notice names,
 * `task_proposal` and malformed items are not rows, as on web.
 */
sealed interface SystemNotice {
    val itemId: String

    /** `chat_failed`: the turn could not run; [message] is the raw diagnostic. */
    data class Failure(override val itemId: String, val reason: String?, val code: String?, val message: String?) : SystemNotice
    /** `agent_warning`: [source] names the Lody path that raised it (stop failures, interrupted work). */
    data class Warning(override val itemId: String, val source: String?, val message: String) : SystemNotice
    /** `session_fork_origin`: the conversation this one was forked from. */
    data class ForkOrigin(override val itemId: String, val sourceSessionId: String, val sourceTitle: String) : SystemNotice
    /** `resume_from_external_chat_history`, optionally cut to fit. */
    data class ResumedHistory(override val itemId: String, val truncated: Boolean) : SystemNotice
    /** `worktree_script`: [phase] `setup` / `cleanup`, [status] `in_progress` / `completed` / `failed`. */
    data class WorktreeScript(override val itemId: String, val phase: String, val status: String, val steps: List<ScriptStep>) : SystemNotice
    /** `session_settled`: targets marked settled, with optional originating session/turn. */
    data class Settled(
        override val itemId: String,
        val targets: List<SettledTarget>,
        val sourceSession: SettledSource?,
        val sourceTurnId: String?,
    ) : SystemNotice
    /** `bot_collab_request`: cross-member Bot collaboration request / notification card. */
    data class BotCollabRequest(
        override val itemId: String,
        val requestId: String,
        val kind: String,
        val toBotId: String?,
        val toBotName: String,
        val toOwnerName: String?,
        val direction: String,
        val fromUserName: String?,
        val prompt: String,
        val status: String?,
        val replyText: String?,
        val rejectionReason: String?,
        val error: String?,
        val createdAt: Long?,
    ) : SystemNotice
    /** `bot_trigger_receipt`: compact receipt for an automated Bot trigger / connector run. */
    data class BotTriggerReceipt(
        override val itemId: String,
        val receiptId: String,
        val pluginId: String?,
        val triggerTitle: String,
        val outcome: String,
        val eventCount: Int,
        val summary: String,
        val detailMarkdown: String?,
        val contextSessionId: String?,
        val deliveryError: String?,
        val card: BotProactiveCard?,
        val actionResolutions: Map<String, BotActionResolution>,
        val createdAt: Long?,
    ) : SystemNotice

    data class ScriptStep(val command: String, val status: String, val output: String)
    data class SettledTarget(val sessionId: String, val title: String?, val settledAt: Long?, val deferred: Boolean)
    data class SettledSource(val sessionId: String, val title: String?)
}

object SystemNoticeEvents {
    private val Statuses = setOf("in_progress", "completed", "failed")

    fun parse(item: JSONObject): SystemNotice? {
        val itemId = item.optString("itemId").ifEmpty { return null }
        if (item.optString("type") == "worktree_script") {
            val phase = item.optString("phase").takeIf { it == "setup" || it == "cleanup" } ?: return null
            val status = item.optString("status").takeIf { it in Statuses } ?: return null
            val steps = item.optJSONArray("steps")?.let { array ->
                (0 until array.length()).mapNotNull { array.optJSONObject(it) }.mapNotNull { step ->
                    val command = step.opt("command") as? String ?: return@mapNotNull null
                    val state = step.optString("status").takeIf { it in Statuses } ?: return@mapNotNull null
                    SystemNotice.ScriptStep(command, state, step.optString("output"))
                }
            }.orEmpty()
            return SystemNotice.WorktreeScript(itemId, phase, status, steps)
        }
        if (item.optString("type") != "system_notice" || item.has("proposal")) return null
        val meta = item.optJSONObject("meta") ?: JSONObject()
        fun text(key: String) = (meta.opt(key) as? String)?.takeIf { it.isNotBlank() }
        return when (item.optString("name")) {
            "chat_failed" -> SystemNotice.Failure(itemId, text("reason"), text("code"), text("message"))
            "agent_warning" -> text("message")?.let { SystemNotice.Warning(itemId, text("source"), it.trim()) }
            "session_fork_origin" -> {
                val id = text("sourceSessionId") ?: return null
                SystemNotice.ForkOrigin(itemId, id, text("sourceTitle") ?: return null)
            }
            "resume_from_external_chat_history" -> SystemNotice.ResumedHistory(itemId, meta.optBoolean("truncated"))
            "session_settled" -> parseSettled(itemId, meta)
            "bot_collab_request" -> parseBotCollabRequest(itemId, meta)
            "bot_trigger_receipt" -> parseBotTriggerReceipt(itemId, meta)
            else -> null
        }
    }

    private fun parseBotCollabRequest(itemId: String, meta: JSONObject): SystemNotice.BotCollabRequest? {
        fun text(key: String) = (meta.opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val requestId = text("requestId") ?: return null
        val prompt = text("prompt") ?: return null
        val rawStatus = text("status")
        // Never expose unpublished `draft_ready` drafts to requesters (Web `toRequesterVisibleCollabStatus`).
        val direction = text("direction")?.takeIf { it == "incoming" || it == "outgoing" } ?: "outgoing"
        val status = if (direction == "outgoing" && rawStatus == "draft_ready") "running" else rawStatus
        return SystemNotice.BotCollabRequest(
            itemId = itemId,
            requestId = requestId,
            kind = text("kind")?.takeIf { it == "request" || it == "notify" } ?: "request",
            toBotId = text("toBotId"),
            toBotName = text("toBotName") ?: "Lody",
            toOwnerName = text("toOwnerName"),
            direction = direction,
            fromUserName = text("fromUserName"),
            prompt = prompt,
            status = status,
            replyText = text("replyText"),
            rejectionReason = text("rejectionReason"),
            error = text("error"),
            createdAt = (meta.opt("createdAt") as? Number)?.toLong()?.takeIf { it > 0L },
        )
    }

    private fun parseBotTriggerReceipt(itemId: String, meta: JSONObject): SystemNotice.BotTriggerReceipt? {
        fun text(key: String) = (meta.opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val receiptId = text("receiptId") ?: return null
        val triggerTitle = text("triggerTitle") ?: return null
        val outcome = text("outcome")?.takeIf { it == "completed" || it == "needs_decision" || it == "failed" } ?: "completed"
        val eventCount = (meta.opt("eventCount") as? Number)?.toInt()?.coerceAtLeast(0) ?: 0
        return SystemNotice.BotTriggerReceipt(
            itemId = itemId,
            receiptId = receiptId,
            pluginId = text("pluginId"),
            triggerTitle = triggerTitle,
            outcome = outcome,
            eventCount = eventCount,
            summary = text("summary").orEmpty(),
            detailMarkdown = text("detailMarkdown"),
            contextSessionId = text("contextSessionId"),
            deliveryError = text("deliveryError"),
            card = meta.optJSONObject("card")?.let(RuntimeProtocol::parseBotCard),
            actionResolutions = RuntimeProtocol.parseBotActionResolutions(meta.optJSONObject("actionResolutions")),
            createdAt = (meta.opt("createdAt") as? Number)?.toLong()?.takeIf { it > 0L },
        )
    }

    private fun parseSettled(itemId: String, meta: JSONObject): SystemNotice.Settled? {
        val rawTargets = meta.optJSONArray("targets") ?: return null
        val targets = (0 until rawTargets.length()).mapNotNull { index ->
            val raw = rawTargets.optJSONObject(index) ?: return@mapNotNull null
            val sessionId = (raw.opt("sessionId") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val title = (raw.opt("title") as? String)?.trim()?.takeIf { it.isNotEmpty() }
            val settledAt = (raw.opt("settledAt") as? Number)?.toDouble()?.takeIf { it.isFinite() }?.toLong()
            val deferred = raw.opt("deferred") == true
            SystemNotice.SettledTarget(sessionId, title, settledAt, deferred)
        }
        if (targets.isEmpty()) return null
        val sourceSession = meta.optJSONObject("sourceSession")?.let { rawSource ->
            val sourceId = (rawSource.opt("sessionId") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return@let null
            val title = (rawSource.opt("title") as? String)?.trim()?.takeIf { it.isNotEmpty() }
            SystemNotice.SettledSource(sourceId, title)
        }
        val sourceTurnId = (meta.opt("sourceTurnId") as? String)?.trim()?.takeIf { it.isNotEmpty() }
        return SystemNotice.Settled(itemId, targets, sourceSession, sourceTurnId)
    }
}
