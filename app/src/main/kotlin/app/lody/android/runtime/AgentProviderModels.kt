package app.lody.android.runtime

/** Native display/edit projection of agentProviders. Environment values never enter native UI. */
data class ProviderMachine(
    val id: String, val name: String, val os: String, val readOnly: Boolean, val online: Boolean, val supportsSetup: Boolean,
    val supportsCodexProfiles: Boolean = false, val supportsAuthentication: Boolean = false, val supportsPiExtensions: Boolean = false,
    /** Why this device cannot add, change or remove the machine's Agents: `not-owner`, `outdated` or `encrypted`. */
    val agentBlock: String? = null,
    /** Claude, Grok and MiniMax built-ins may run on an isolated account. */
    val supportsAgentProfiles: Boolean = false,
) {
    /** Refreshing models and signing in need only ownership and a live machine. */
    val canManage: Boolean get() = !readOnly && online
    /** Agents live on the machine, so changing them also needs the machine to accept the request. */
    val canChange: Boolean get() = canManage && agentBlock == null
}
/**
 * [needsReview]: left from before the machine owned its Agents; it refuses to run (or refresh) them until reviewed.
 * [brandId]: a preset brand, so not a plain built-in of its agent type. [account]: `custom-api`, `isolated`,
 * `isolated-shared` or `gateway`; null means the machine's own sign-in. [capabilitiesReadAt]: epoch ms the machine
 * last read this provider's models and modes. [quotaRefreshable]: the machine can re-read its subscription quota.
 */
data class AgentProvider(val id: String, val machineId: String, val name: String, val prompt: String, val cliType: String, val agentType: String, val command: String, val args: List<String>, val readOnly: Boolean, val needsReview: Boolean = false, val brandId: String? = null, val account: String? = null, val capabilitiesReadAt: Long? = null, val quotaRefreshable: Boolean = false, /** When the machine last read a usable model list (desktop `previousModelListTime`). */ val modelListReadAt: Long? = null)
data class ProviderSetup(val id: String, val machineId: String, val name: String, val agentType: String, val status: String, val attempt: Int, val canRetry: Boolean, val canDelete: Boolean, val failureCode: String?)
data class ProviderCatalogEntry(val id: String, val name: String, val cliType: String, val agentType: String, val presetId: String? = null)
data class AgentProviders(val machines: List<ProviderMachine>, val providers: List<AgentProvider>, val setups: List<ProviderSetup>, val catalog: List<ProviderCatalogEntry>, val authRequired: Boolean = false, val presets: List<ProviderPreset> = emptyList())
data class ProviderFields(val name: String, val prompt: String, val cliType: String, val agentType: String, val command: String, val args: List<String>, val advanced: ProviderAdvanced? = null) {
    val valid: Boolean get() = name.trim().isNotEmpty() && name.length <= 200 && prompt.length <= 32000 &&
        command.length <= 4096 && args.size <= 128 && args.all { it.length <= 4096 } &&
        listOf(name, prompt, command).none { '\u0000' in it } && args.none { '\u0000' in it } &&
        (cliType != "custom" || command.isNotBlank()) && cliType.isNotBlank() && agentType.isNotBlank()
}
sealed interface ProviderAction {
    data class ListMachine(val machineId: String) : ProviderAction
    data object List : ProviderAction
    data class Save(val machineId: String, val id: String, val base: AgentProvider?, val fields: ProviderFields) : ProviderAction
    data class Delete(val base: AgentProvider) : ProviderAction
    data class Refresh(val base: AgentProvider) : ProviderAction
    data class RetrySetup(val setup: ProviderSetup) : ProviderAction
    data class DeleteSetup(val setup: ProviderSetup) : ProviderAction
}
