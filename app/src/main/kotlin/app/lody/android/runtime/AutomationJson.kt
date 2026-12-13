package app.lody.android.runtime

import org.json.JSONArray
import org.json.JSONObject

internal object AutomationJson {
    fun command(command: SessionAutomationCommand): JSONObject = when (command) {
        SessionAutomationCommand.ListWaits -> JSONObject().put("action", "list")
        SessionAutomationCommand.GetSettings -> JSONObject().put("action", "settings")
        is SessionAutomationCommand.Cancel -> JSONObject().put("action", "cancel").put("id", command.id)
        is SessionAutomationCommand.Configure -> JSONObject()
            .put("action", "configure")
            .put("settings", encodeSettings(command.settings))
    }

    private fun encodeSettings(settings: AutomationSettings): JSONObject = JSONObject().apply {
        settings.recoverCapacity?.let { put("recoverCapacity", it) }
        settings.archiveAfterMerge?.let { put("archiveAfterMerge", it) }
        settings.compactWhenIdleEnabled?.let { put("compactWhenIdleEnabled", it) }
        settings.compactWhenIdle?.let { c ->
            put(
                "compactWhenIdle",
                JSONObject()
                    .put("contextTokens", c.contextTokens)
                    .put("cacheTtlMs", c.cacheTtlMs)
                    .put("leadTimeMs", c.leadTimeMs),
            )
        }
        settings.autoDeliverEnabled?.let { put("autoDeliverEnabled", it) }
        settings.autoDeliver?.let { d ->
            put(
                "autoDeliver",
                JSONObject()
                    .put("fixCi", d.fixCi)
                    .put("resolveConflicts", d.resolveConflicts)
                    .put("merge", d.merge)
                    .put("mergeMethod", d.mergeMethod.wire)
                    .apply {
                        if (!d.prUrls.isNullOrEmpty()) put("prUrls", JSONArray(d.prUrls))
                    },
            )
        }
    }

    fun reply(json: JSONObject): SessionAutomationReply {
        val ok = json.optBoolean("ok", false)
        val waits = json.optJSONArray("waits")?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::parseWait) }
        }
        val settings = json.optJSONObject("settings")?.let(::parseSettings)
        val error = json.optString("error").ifBlank { null }
        val status = (json.opt("status") as? Number)?.toInt()
        return SessionAutomationReply(ok = ok, waits = waits, settings = settings, error = error, status = status)
    }

    private fun parseWait(json: JSONObject): AutomationWait? {
        val id = json.optString("id").ifBlank { return null }
        val sessionId = json.optString("sessionId").ifBlank { return null }
        val state = json.optString("state").ifBlank { return null }
        val nextCheckAt = (json.opt("nextCheckAt") as? Number)?.toLong() ?: return null
        val expiresAt = (json.opt("expiresAt") as? Number)?.toLong()
        val reason = (json.opt("reason") as? String)
        val lastError = (json.opt("lastError") as? String)
        val continuation = json.optJSONObject("continuation")?.let { cont ->
            val contState = cont.optString("state").ifBlank { return@let null }
            AutomationWaitContinuation(
                state = contState,
                reason = cont.optString("reason").ifBlank { null },
            )
        }
        return AutomationWait(
            id = id,
            sessionId = sessionId,
            reason = reason,
            state = state,
            nextCheckAt = nextCheckAt,
            expiresAt = expiresAt,
            lastError = lastError,
            continuation = continuation,
        )
    }

    private fun parseSettings(json: JSONObject): AutomationSettings {
        val compact = json.optJSONObject("compactWhenIdle")?.let { c ->
            AutomationCompactWhenIdle(
                contextTokens = (c.opt("contextTokens") as? Number)?.toInt() ?: 300_000,
                cacheTtlMs = (c.opt("cacheTtlMs") as? Number)?.toInt() ?: 600_000,
                leadTimeMs = (c.opt("leadTimeMs") as? Number)?.toInt() ?: 60_000,
            )
        }
        val autoDeliver = json.optJSONObject("autoDeliver")?.let { d ->
            val urls = d.optJSONArray("prUrls")?.let { arr ->
                (0 until arr.length()).mapNotNull { (arr.opt(it) as? String)?.ifBlank { null } }
            }
            AutomationAutoDeliverOptions(
                fixCi = d.opt("fixCi") != false,
                resolveConflicts = d.opt("resolveConflicts") != false,
                merge = d.opt("merge") != false,
                mergeMethod = AutoDeliverMergeMethod.fromWire(d.optString("mergeMethod")),
                prUrls = urls?.takeIf { it.isNotEmpty() },
            )
        }
        return AutomationSettings(
            recoverCapacity = json.opt("recoverCapacity") as? Boolean,
            archiveAfterMerge = json.opt("archiveAfterMerge") as? Boolean,
            compactWhenIdleEnabled = json.opt("compactWhenIdleEnabled") as? Boolean,
            compactWhenIdle = compact,
            autoDeliverEnabled = json.opt("autoDeliverEnabled") as? Boolean,
            autoDeliver = autoDeliver,
        )
    }
}
