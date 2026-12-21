package app.lody.android.home

import androidx.compose.runtime.*
import app.lody.android.runtime.*
import java.util.UUID

internal const val DEEPSEEK_OFFICIAL_URL = "https://api.deepseek.com/anthropic"
internal const val CODEX_DEFAULT_URL = "https://api.openai.com/v1"

/** Built-ins that may run on an isolated OAuth account besides the machine's own login. */
internal val MANAGED_ACCOUNT_AGENTS = setOf("claude", "grok", "minimax")
/** Built-ins whose terms forbid multi-account isolation; they always use the machine's login. */
internal val RESTRICTED_ACCOUNT_AGENTS = setOf("antigravity", "kimi")
/** Built-ins whose row names the account they run with (desktop `provider-row.tsx`). */
private val ACCOUNT_FACT_AGENTS = setOf("codex") + MANAGED_ACCOUNT_AGENTS

/** Desktop `resolveBuiltinAccountModeState` policies. */
internal enum class AccountPolicy { None, Restricted, Codex, ManagedOauth }

/** Account selections: machine default, Codex ChatGPT or Custom API, or a new isolated OAuth account. */
internal object AccountMode {
    const val DEFAULT = "default"
    const val CHATGPT = "chatgpt"
    const val API_KEY = "api-key"
    const val OAUTH = "oauth"
}

/**
 * Plain built-ins of [agentType] on [machineId] that use the machine's sign-in pool: providers without
 * a preset brand or gateway, plus pending setups, excluding [excludeId] (desktop `countExistingNativeBuiltinProviders`).
 */
internal fun countSameBuiltinProviders(
    providers: List<AgentProvider>,
    setups: List<ProviderSetup>,
    machineId: String,
    agentType: String,
    excludeId: String? = null,
): Int {
    val ids = providers.filter {
        it.id != excludeId && it.machineId == machineId && it.cliType == "builtin" && it.agentType == agentType &&
            it.brandId == null && it.account != "gateway"
    }.map { it.id } + setups.filter { it.id != excludeId && it.machineId == machineId && it.agentType == agentType }.map { it.id }
    return ids.toSet().size
}

/** Which account a built-in row runs with, as desktop's provider row states it; null when the row states none. */
internal enum class ProviderAccountFact { CustomApi, Isolated, IsolatedShared, MachineDefault }

internal fun providerAccountFact(provider: AgentProvider): ProviderAccountFact? {
    if (provider.cliType != "builtin" || provider.agentType !in ACCOUNT_FACT_AGENTS || provider.brandId != null) return null
    return when (provider.account) {
        "gateway" -> null
        "custom-api" -> ProviderAccountFact.CustomApi
        "isolated" -> ProviderAccountFact.Isolated
        "isolated-shared" -> ProviderAccountFact.IsolatedShared
        else -> ProviderAccountFact.MachineDefault
    }
}

/**
 * Shared mutable draft for creating or editing a provider across Level 2 and Level 3 screens.
 * Untouched server-owned fields stay omitted on save so stored values remain intact.
 */
@Stable
internal class ProviderDraftState(
    val machine: ProviderMachine,
    val base: AgentProvider?,
    selectedOption: ProviderCatalogEntry?,
    val presets: List<ProviderPreset>,
    /** Other plain built-ins of this agent type on the machine ([countSameBuiltinProviders]). */
    val existingSameAgentCount: Int = 0,
    val providerId: String = base?.id ?: UUID.randomUUID().toString().lowercase(),
) {
    var selected by mutableStateOf(selectedOption)
    var detail by mutableStateOf<ProviderDetail?>(null)
    var capabilities by mutableStateOf(ProviderCapabilities())

    // Basics
    var name by mutableStateOf(base?.name ?: selectedOption?.name.orEmpty())
    var prompt by mutableStateOf(base?.prompt.orEmpty())
    var commandLine by mutableStateOf(formatCustomCommandLine(base?.command.orEmpty(), base?.args.orEmpty()))

    // Account & Connection
    var presetModeId by mutableStateOf<String?>(presets.find { it.id == selectedOption?.presetId }?.modes?.firstOrNull()?.id)
    var endpointValue by mutableStateOf<String?>(null)
    var presetChanged by mutableStateOf(false)
    var deepSeekCustomEndpoint by mutableStateOf(false)
    var deepSeekEndpointChanged by mutableStateOf(false)
    var credentialDraft by mutableStateOf("")
    var codexSupported by mutableStateOf(machine.supportsCodexProfiles)
    var agentProfilesSupported by mutableStateOf(machine.supportsAgentProfiles)
    /** The user's explicit account choice on create; null keeps the default chosen by [existingSameAgentCount]. */
    var accountSelection by mutableStateOf<String?>(null)
    var codexUrl by mutableStateOf(CODEX_DEFAULT_URL)
    var profileSharedAssets by mutableStateOf(false)
    var profileSharedAssetsChanged by mutableStateOf(false)
    /** One isolated-account id per draft, used for a Codex or OAuth account alike. */
    private val accountProfileId: String = UUID.randomUUID().toString().lowercase()

    // Title generation (explicit user choices only; unset stays empty)
    var titleValues by mutableStateOf<Map<String, Any>>(emptyMap())
    var titleChanged by mutableStateOf(false)

    // Environment (write-only patch: absent = keep, null = remove, string = replace)
    var envKeys by mutableStateOf<List<String>>(emptyList())
    var envPatch by mutableStateOf<Map<String, String?>>(emptyMap())

    // Non-blocking refresh & load status
    var detailLoading by mutableStateOf(false)
    var detailFailed by mutableStateOf(false)
    var refreshingModels by mutableStateOf(false)
    var refreshModelName by mutableStateOf("")
    var refreshIndex by mutableStateOf(0)
    var refreshTotal by mutableStateOf(0)
    var refreshError by mutableStateOf<String?>(null)
    var authRequired by mutableStateOf(false)

    val isNew: Boolean get() = base == null
    val isReadOnly: Boolean get() = machine.readOnly || base?.readOnly == true
    val cliType: String get() = selected?.cliType ?: base?.cliType.orEmpty()
    val agentType: String get() = selected?.agentType ?: base?.agentType.orEmpty()
    val preset: ProviderPreset? get() = selected?.presetId?.let { id -> presets.find { it.id == id } }
    val activePresetMode: ProviderPresetMode? get() = preset?.let { p -> p.modes.find { it.id == presetModeId } ?: p.modes.firstOrNull() }
    val isDeepSeek: Boolean get() = cliType == "builtin" && agentType == "deepseek"
    val isCustom: Boolean get() = cliType == "custom"
    /** A plain built-in: no preset, brand or gateway. */
    private val nativeBuiltin: Boolean
        get() = cliType == "builtin" && preset == null && base?.brandId == null && base?.account != "gateway"
    val accountPolicy: AccountPolicy
        get() = when {
            !nativeBuiltin -> AccountPolicy.None
            agentType in RESTRICTED_ACCOUNT_AGENTS -> AccountPolicy.Restricted
            agentType == "codex" && codexSupported -> AccountPolicy.Codex
            agentType in MANAGED_ACCOUNT_AGENTS && agentProfilesSupported -> AccountPolicy.ManagedOauth
            else -> AccountPolicy.None
        }
    /** The selected account; a new provider defaults to Machine default only while none of its type exists. */
    val accountMode: String
        get() = when (accountPolicy) {
            AccountPolicy.Codex -> if (isNew) accountSelection ?: (if (existingSameAgentCount > 0) AccountMode.CHATGPT else AccountMode.DEFAULT)
                else detail?.codexAuth?.mode ?: AccountMode.DEFAULT
            AccountPolicy.ManagedOauth -> if (isNew) accountSelection ?: (if (existingSameAgentCount > 0) AccountMode.OAUTH else AccountMode.DEFAULT)
                else if (detail?.accountProfile != null) AccountMode.OAUTH else AccountMode.DEFAULT
            else -> detail?.codexAuth?.mode ?: if (detail?.accountProfile != null) AccountMode.OAUTH else AccountMode.DEFAULT
        }
    /** Runs on its own Codex or OAuth account rather than the machine's login. */
    val hasIsolatedAccount: Boolean
        get() = if (isNew) accountPolicy in setOf(AccountPolicy.Codex, AccountPolicy.ManagedOauth) && accountMode != AccountMode.DEFAULT
            else detail?.codexAuth != null || detail?.accountProfile != null
    /** Creating another provider of this type on the machine's shared login. */
    val showsSharedDefaultWarning: Boolean
        get() = isNew && existingSameAgentCount > 0 && accountMode == AccountMode.DEFAULT &&
            accountPolicy in setOf(AccountPolicy.Codex, AccountPolicy.ManagedOauth)
    /** Antigravity and Kimi on create warn that another provider shares the machine login. */
    val restrictedMultipleProviders: Boolean get() = isNew && existingSameAgentCount > 0
    val isCodexApiKeyCreate: Boolean get() = isNew && accountPolicy == AccountPolicy.Codex && accountMode == AccountMode.API_KEY

    fun selectAccountMode(mode: String) {
        if (!isNew) return
        accountSelection = mode
        if (mode == AccountMode.DEFAULT) profileSharedAssets = false
    }
    val hasCredentials: Boolean get() = preset != null || isDeepSeek
    val supportsAuthentication: Boolean get() = !isNew && !isReadOnly && machine.online && detail?.supportsAuthentication == true

    val protectedEnvKeys: Set<String>
        get() = when {
            preset != null -> (preset!!.protectedEnvKeys + preset!!.tokenEnvKey).toSet()
            isDeepSeek -> setOf("DEEPSEEK_API_KEY", "DEEPSEEK_BASE_URL")
            else -> emptySet()
        }

    val tokenEnvKey: String?
        get() = preset?.tokenEnvKey ?: if (isDeepSeek) "DEEPSEEK_API_KEY" else null

    val hasSavedCredential: Boolean
        get() = tokenEnvKey?.let { it in envKeys } == true

    val currentEndpointText: String
        get() = when {
            isDeepSeek -> endpointValue ?: detail?.endpoints?.get("DEEPSEEK_BASE_URL") ?: DEEPSEEK_OFFICIAL_URL
            else -> endpointValue ?: detail?.endpoints?.get("ANTHROPIC_BASE_URL") ?: activePresetMode?.endpoint ?: activePresetMode?.endpoints?.firstOrNull()?.url.orEmpty()
        }

    fun titleOptions(modelLabel: String, modeLabel: String): List<ProviderOption> {
        val options = capabilities.options.toMutableList()
        if (capabilities.models.isNotEmpty() && options.none { it.id == "model" }) {
            options.add(0, ProviderOption("model", modelLabel, "select", null, null, capabilities.models))
        }
        if (capabilities.modes.isNotEmpty() && options.none { it.id == "mode" }) {
            options.add(ProviderOption("mode", modeLabel, "select", null, null, capabilities.modes))
        }
        return options
    }

    fun showsTitleGeneration(modelLabel: String, modeLabel: String): Boolean =
        preset == null && !capabilities.sessionTitle && titleOptions(modelLabel, modeLabel).isNotEmpty()

    val visibleEnvKeys: List<String>
        get() = (envKeys + envPatch.keys).distinct().filterNot { it in protectedEnvKeys }.sorted()

    val effectiveEnvCount: Int
        get() = visibleEnvKeys.count { key -> if (envPatch.containsKey(key)) envPatch[key] != null else key in envKeys }

    val envHasPendingChanges: Boolean
        get() = envPatch.keys.any { it !in protectedEnvKeys }

    val parsedCustomCommand: Pair<String, List<String>>?
        get() = parseCustomCommandLine(commandLine)

    val hasChanges: Boolean
        get() {
            if (isNew) return true
            val orig = base ?: return true
            if (name.trim() != orig.name) return true
            if (prompt != orig.prompt) return true
            if (isCustom) {
                val parsed = parsedCustomCommand
                if ((parsed?.first ?: "") != orig.command || (parsed?.second ?: emptyList<String>()) != orig.args) return true
            }
            if (credentialDraft.isNotEmpty() || presetChanged || deepSeekEndpointChanged) return true
            if (titleChanged || envHasPendingChanges) return true
            if (profileSharedAssetsChanged && profileSharedAssets != detail?.profileSharedAssets) return true
            return false
        }

    val isValid: Boolean
        get() {
            if (name.trim().isEmpty() || name.length > 200) return false
            // The machine does not publish a launch command, so an existing Agent may leave it blank to keep it.
            if (isCustom && parsedCustomCommand == null && (isNew || commandLine.isNotBlank())) return false
            if (isNew && hasCredentials && credentialDraft.isEmpty()) return false
            val prefix = activePresetMode?.tokenPrefix
            if (prefix != null && credentialDraft.isNotEmpty() && !credentialDraft.startsWith(prefix)) return false
            if (isDeepSeek && deepSeekCustomEndpoint && currentEndpointText.trim().isEmpty()) return false
            if (isCodexApiKeyCreate && codexUrl.trim().isEmpty()) return false
            return cliType.isNotBlank() && agentType.isNotBlank()
        }

    fun load(loaded: ProviderDetail) {
        detail = loaded
        capabilities = loaded.capabilities
        codexSupported = loaded.supportsCodexProfiles
        agentProfilesSupported = loaded.supportsAgentProfiles || machine.supportsAgentProfiles
        profileSharedAssets = loaded.profileSharedAssets
        profileSharedAssetsChanged = false
        envKeys = loaded.envKeys
        titleValues = loaded.titleValues
        titleChanged = false
        loaded.presetId?.let { pid ->
            presets.find { it.id == pid }?.let { p ->
                selected = ProviderCatalogEntry(p.id, p.name, p.cliType, p.agentType, p.id)
            }
        }
        loaded.codexAuth?.baseUrl?.let { codexUrl = it }
        val currentUrl = loaded.endpoints.values.firstOrNull()
        if (currentUrl != null) {
            endpointValue = currentUrl
            if (isDeepSeek) {
                deepSeekCustomEndpoint = currentUrl.trim().lowercase() != DEEPSEEK_OFFICIAL_URL
            } else {
                preset?.let { p ->
                    presetModeId = p.modes.firstOrNull { m -> m.endpoint == currentUrl || m.endpoints.any { it.url == currentUrl } }?.id
                        ?: p.modes.firstOrNull { it.customEndpoint }?.id
                        ?: presetModeId
                }
            }
        } else if (isDeepSeek) {
            deepSeekCustomEndpoint = false
        }
        presetChanged = false
        deepSeekEndpointChanged = false
    }

    fun updateCapabilities(next: ProviderCapabilities, needsAuth: Boolean = false) {
        capabilities = next
        authRequired = needsAuth
    }

    fun clearSecrets() {
        credentialDraft = ""
        envPatch = emptyMap()
    }

    fun titleSummary(modelLabel: String, modeLabel: String, enabledLabel: String, disabledLabel: String): String? {
        if (!showsTitleGeneration(modelLabel, modeLabel)) return null
        return titleOptions(modelLabel, modeLabel).mapNotNull { option ->
            val override = titleValues[option.id] ?: return@mapNotNull null
            when {
                option.type == "boolean" -> (override as? Boolean)?.let { "${option.name}: ${if (it) enabledLabel else disabledLabel}" }
                override is String && override.isNotEmpty() -> option.choices.find { it.id == override }?.name ?: override
                else -> null
            }
        }.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    fun buildFields(): ProviderFields {
        val patch = envPatch.filterKeys { it !in protectedEnvKeys }.toMutableMap()
        val endpoint = currentEndpointText.trim()
        var outPresetId: String? = null
        var outPresetModeId: String? = null
        var outPresetEndpoint: String? = null
        if (preset != null) {
            if (detail == null || presetChanged || credentialDraft.isNotEmpty() || detail?.presetId != preset!!.id) {
                outPresetId = preset!!.id
                outPresetModeId = activePresetMode?.id
                outPresetEndpoint = endpoint.takeIf { it.isNotEmpty() }
            }
            if (credentialDraft.isNotEmpty()) patch[preset!!.tokenEnvKey] = credentialDraft
        } else if (isDeepSeek) {
            if (credentialDraft.isNotEmpty()) patch["DEEPSEEK_API_KEY"] = credentialDraft
            if (isNew || deepSeekEndpointChanged) {
                val targetUrl = if (deepSeekCustomEndpoint) endpoint else DEEPSEEK_OFFICIAL_URL
                patch["DEEPSEEK_BASE_URL"] = targetUrl.takeIf { it.isNotEmpty() }
            }
        }

        // The account is fixed once created: an edit never sends codexAuth or accountProfile.
        val mode = accountMode
        val outCodexAuth = if (isNew && accountPolicy == AccountPolicy.Codex && mode != AccountMode.DEFAULT) {
            ProviderCodexAuth(mode, accountProfileId, if (mode == AccountMode.API_KEY) codexUrl.trim() else null)
        } else null
        val outAccountProfile = if (isNew && accountPolicy == AccountPolicy.ManagedOauth && mode == AccountMode.OAUTH) {
            ProviderAccountProfile(AccountMode.OAUTH, accountProfileId)
        } else null
        val outSharedAssets = when {
            !hasIsolatedAccount -> null
            isNew -> true.takeIf { profileSharedAssets }
            profileSharedAssetsChanged && profileSharedAssets != detail?.profileSharedAssets -> profileSharedAssets
            else -> null
        }

        val outTitleValues = if (titleChanged && titleValues.isNotEmpty()) titleValues else null
        val outClearTitle = titleChanged && titleValues.isEmpty()

        val advanced = ProviderAdvanced(
            detailRevision = detail?.revision,
            envPatch = patch.takeIf { it.isNotEmpty() },
            titleValues = outTitleValues,
            clearTitleGeneration = outClearTitle,
            codexAuth = outCodexAuth,
            accountProfile = outAccountProfile,
            profileSharedAssets = outSharedAssets,
            presetId = outPresetId,
            presetModeId = outPresetModeId,
            presetEndpoint = outPresetEndpoint,
        )

        val parsedCustom = if (isCustom) parsedCustomCommand else null
        return ProviderFields(
            name = name.trim(),
            prompt = prompt,
            cliType = cliType,
            agentType = agentType,
            command = parsedCustom?.first.orEmpty(),
            args = parsedCustom?.second.orEmpty(),
            advanced = advanced,
        )
    }
}

internal fun formatCustomCommandLine(command: String, args: List<String>): String {
    val trimmed = command.trim()
    if (trimmed.isEmpty()) return ""
    return (listOf(trimmed) + args).joinToString(" ") { token ->
        if (token.any { it.isWhitespace() || it == '"' || it == '\'' || it == '\\' }) {
            "\"${token.replace("\\", "\\\\").replace("\"", "\\\"")}\""
        } else token
    }
}

internal fun parseCustomCommandLine(line: String): Pair<String, List<String>>? {
    val tokens = mutableListOf<String>()
    val current = StringBuilder()
    var inToken = false
    var quote: Char? = null
    var escaping = false

    for (ch in line) {
        if (escaping) {
            current.append(ch)
            inToken = true
            escaping = false
            continue
        }
        if (ch == '\\' && quote != '\'') {
            escaping = true
            inToken = true
            continue
        }
        if (quote != null) {
            if (ch == quote) quote = null else current.append(ch)
            continue
        }
        if (ch == '"' || ch == '\'') {
            quote = ch
            inToken = true
            continue
        }
        if (ch.isWhitespace()) {
            if (inToken) {
                tokens += current.toString()
                current.setLength(0)
                inToken = false
            }
            continue
        }
        current.append(ch)
        inToken = true
    }
    if (quote != null || escaping) return null
    if (inToken) tokens += current.toString()
    val first = tokens.firstOrNull()?.takeIf { it.isNotEmpty() } ?: return null
    return first to tokens.drop(1)
}
