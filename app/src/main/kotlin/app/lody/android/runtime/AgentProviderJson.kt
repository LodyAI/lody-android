package app.lody.android.runtime

import org.json.JSONArray
import org.json.JSONObject

private val AGENT_BLOCKS = setOf("not-owner", "outdated", "encrypted")
private val PROVIDER_ACCOUNTS = setOf("custom-api", "isolated", "isolated-shared", "gateway")

internal object AgentProviderJson {
    private fun JSONObject.rows(key: String): List<JSONObject> = getJSONArray(key).let { rows -> (0 until rows.length()).map { rows.getJSONObject(it) } }
    private fun JSONObject.strings(key: String): List<String> = optJSONArray(key)?.let { rows -> (0 until rows.length()).map { rows.getString(it) } }.orEmpty()
    /** A positive, finite epoch-ms time (`capabilitiesReadAt`, `modelListReadAt`), else unknown. */
    private fun JSONObject.readAt(key: String = "capabilitiesReadAt"): Long? = if (isNull(key)) null
        else optDouble(key, Double.NaN).takeIf { it.isFinite() && it > 0 }?.toLong()
    fun result(value: JSONObject): AgentProviders {
        if (value.has("error")) throw RuntimeException(RuntimeFault(value.getString("error"), RuntimeErrorCategory.BUSINESS))
        return AgentProviders(
            value.rows("machines").map { ProviderMachine(it.getString("id"), it.getString("name"), it.optString("os"), it.optBoolean("readOnly", true), it.optBoolean("online"), it.optBoolean("supportsSetup"), it.optBoolean("supportsCodexProfiles"), it.optBoolean("supportsAuthentication"), it.optBoolean("supportsPiExtensions"), it.optString("agentBlock").takeIf { block -> block in AGENT_BLOCKS }, it.optBoolean("supportsAgentProfiles")) },
            value.rows("providers").map { AgentProvider(it.getString("id"), it.getString("machineId"), it.getString("name"), it.optString("prompt"), it.getString("cliType"), it.getString("agentType"), it.optString("command"), it.strings("args"), it.optBoolean("readOnly", true), it.optBoolean("needsReview"), it.optString("brandId").takeIf { b -> b.isNotBlank() && b != "null" }, it.optString("account").takeIf { a -> a in PROVIDER_ACCOUNTS }, it.readAt(), it.optBoolean("quotaRefreshable"), it.readAt("modelListReadAt")) },
            value.rows("setups").map { ProviderSetup(it.getString("id"), it.getString("machineId"), it.getString("name"), it.getString("agentType"), it.getString("status"), it.getInt("attempt"), it.optBoolean("canRetry"), it.optBoolean("canDelete"), it.optString("failureCode").takeIf { code -> code.isNotBlank() }) },
            value.rows("catalog").map { ProviderCatalogEntry(it.getString("id"), it.getString("name"), it.getString("cliType"), it.getString("agentType"), it.optString("presetId").takeIf { p -> p.isNotBlank() && p != "null" }) },
            value.optBoolean("authRequired"), ProviderDetailsJson.presets(value),
        )
    }
    /** The list in [result]'s own shape for the settings snapshot cache (presets are left out; display only). */
    fun encode(value: AgentProviders): JSONObject = JSONObject()
        .put("machines", JSONArray(value.machines.map { m ->
            JSONObject().put("id", m.id).put("name", m.name).put("os", m.os).put("readOnly", m.readOnly).put("online", m.online)
                .put("supportsSetup", m.supportsSetup).put("supportsCodexProfiles", m.supportsCodexProfiles)
                .put("supportsAuthentication", m.supportsAuthentication).put("supportsPiExtensions", m.supportsPiExtensions)
                .put("supportsAgentProfiles", m.supportsAgentProfiles).apply { m.agentBlock?.let { put("agentBlock", it) } }
        }))
        .put("providers", JSONArray(value.providers.map { p ->
            provider(p).put("needsReview", p.needsReview).put("quotaRefreshable", p.quotaRefreshable).apply {
                p.brandId?.let { put("brandId", it) }
                p.account?.let { put("account", it) }
                p.capabilitiesReadAt?.let { put("capabilitiesReadAt", it) }
                p.modelListReadAt?.let { put("modelListReadAt", it) }
            }
        }))
        .put("setups", JSONArray(value.setups.map(::setup)))
        .put("catalog", JSONArray(value.catalog.map { c ->
            JSONObject().put("id", c.id).put("name", c.name).put("cliType", c.cliType).put("agentType", c.agentType)
                .apply { c.presetId?.let { put("presetId", it) } }
        }))
    private fun provider(item: AgentProvider) = JSONObject().put("id", item.id).put("machineId", item.machineId)
        .put("name", item.name).put("prompt", item.prompt).put("cliType", item.cliType).put("agentType", item.agentType)
        .put("command", item.command).put("args", JSONArray(item.args)).put("readOnly", item.readOnly)
    private fun setup(item: ProviderSetup) = JSONObject().put("id", item.id).put("machineId", item.machineId).put("name", item.name)
        .put("agentType", item.agentType).put("status", item.status).put("attempt", item.attempt)
        .put("canRetry", item.canRetry).put("canDelete", item.canDelete).apply { item.failureCode?.let { put("failureCode", it) } }
    fun request(action: ProviderAction): JSONObject = JSONObject().apply {
        when (action) {
            is ProviderAction.ListMachine -> { put("action", "list"); put("machineId", action.machineId) }
            ProviderAction.List -> put("action", "list")
            is ProviderAction.Save -> {
                put("action", "save"); put("machineId", action.machineId); put("id", action.id)
                put("base", action.base?.let(::provider) ?: JSONObject.NULL)
                put("fields", JSONObject().put("name", action.fields.name.trim()).put("prompt", action.fields.prompt)
                    .put("cliType", action.fields.cliType).put("agentType", action.fields.agentType)
                    .put("command", action.fields.command).put("args", JSONArray(action.fields.args)).also { ProviderDetailsJson.advanced(it, action.fields.advanced) })
            }
            is ProviderAction.Delete -> { put("action", "delete"); put("base", provider(action.base)) }
            is ProviderAction.Refresh -> { put("action", "refresh"); put("base", provider(action.base)) }
            is ProviderAction.RetrySetup -> { put("action", "retrySetup"); put("setup", setup(action.setup)) }
            is ProviderAction.DeleteSetup -> { put("action", "deleteSetup"); put("setup", setup(action.setup)) }
        }
    }
}
