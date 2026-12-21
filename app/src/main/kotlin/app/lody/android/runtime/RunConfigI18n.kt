package app.lody.android.runtime

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import app.lody.android.R

/**
 * Localizes ACP run-config labels by id, mirroring desktop `acp-selector-i18n.ts` (same wording).
 *
 * Policy: option ids that Lody's own adapters (Claude, Codex, Kimi, Pi, DeepSeek, Grok, all
 * `cliType = builtin`) or Lody itself define are translated, keyed by agent, config id and option
 * value. Anything else — registry/custom agents, model names, unknown ids — keeps the provider's
 * text verbatim. The id decides, never the displayed text, with one exception: the synthesized
 * literal `Mode` / `Model` titles are translated for every agent. Effort ladders, on/off selects,
 * Plan and Fast are Lody's shared vocabulary and are translated for every agent.
 *
 * Pure (returns resource ids) so it is testable on the JVM; [RunConfigLabels] resolves them.
 */
object RunConfigI18n {
    private const val PLAN_MODE_CONFIG_ID = "plan_mode"
    private val FastModeConfigIds = setOf("fast-mode", "fast")
    private const val SPEED_CONFIG_ID = "speed"

    /** Camel-case spellings some agents report for the same permission modes. */
    fun normalizePermissionModeId(id: String): String = when (id) {
        "acceptEdits" -> "accept-edits"
        "dontAsk" -> "dont-ask"
        "bypassPermissions" -> "bypass-permissions"
        else -> id
    }

    private val ClaudeModes = mapOf(
        "default" to R.string.run_config_permission_manual,
        "accept-edits" to R.string.run_config_permission_accept_edits,
        "plan" to R.string.run_config_title_plan,
        "auto" to R.string.run_config_permission_auto,
        "bypass-permissions" to R.string.run_config_permission_bypass,
        "dont-ask" to R.string.run_config_permission_dont_ask,
    )
    private val CodexModes = mapOf(
        "read-only" to R.string.run_config_permission_read_only,
        "agent" to R.string.run_config_permission_agent,
        "agent-auto-review" to R.string.run_config_permission_auto_review,
        "agent-full-access" to R.string.run_config_permission_full_access,
    )
    private val KimiModes = mapOf(
        "default" to R.string.run_config_value_default,
        "plan" to R.string.run_config_title_plan,
        "auto" to R.string.run_config_permission_auto,
        "yolo" to R.string.run_config_permission_yolo,
    )
    private val DeepSeekModes = mapOf(
        "read-only" to R.string.run_config_permission_read_only,
        "workspace-write" to R.string.run_config_permission_workspace_write,
        "danger-full-access" to R.string.run_config_permission_full_access,
    )
    private val DeepSeekAgentPresets = mapOf(
        "standard" to R.string.run_config_agent_preset_standard,
        "ptc" to R.string.run_config_agent_preset_ptc,
        "minimal" to R.string.run_config_agent_preset_minimal,
        "cordis" to R.string.run_config_agent_preset_cordis,
    )
    private val GrokInteraction = mapOf(
        "agent" to R.string.run_config_permission_agent,
        "plan" to R.string.run_config_title_plan,
        "ask" to R.string.run_config_grok_interaction_ask,
    )
    private val GrokPermission = mapOf(
        "ask" to R.string.run_config_grok_permission_ask,
        "auto" to R.string.run_config_permission_auto,
        "always-approve" to R.string.run_config_grok_permission_always_approve,
    )
    private val OnOff = mapOf(
        "on" to R.string.run_config_value_on,
        "off" to R.string.run_config_value_off,
    )
    private val Effort = mapOf(
        "default" to R.string.run_config_value_default,
        "off" to R.string.run_config_value_off,
        "minimal" to R.string.run_config_effort_minimal,
        "low" to R.string.run_config_effort_low,
        "medium" to R.string.run_config_effort_medium,
        "high" to R.string.run_config_effort_high,
        "xhigh" to R.string.run_config_effort_xhigh,
        "max" to R.string.run_config_effort_max,
        "ultra" to R.string.run_config_effort_ultra,
    )
    private val SpeedTiers = mapOf(
        "off" to R.string.run_config_speed_standard,
        "standard" to R.string.run_config_speed_standard,
        "fast" to R.string.run_config_speed_fast,
        "ultrafast" to R.string.run_config_speed_ultrafast,
    )
    private val PresetModes = mapOf(
        "default" to R.string.run_config_value_default,
        "pay-as-you-go" to R.string.run_config_preset_mode_pay_as_you_go,
    )

    private class Vocabulary(
        /** The agent's mode / permission list, keyed by normalized permission id. */
        val modes: Map<String, Int>,
        val titles: Map<String, Int>,
        val values: Map<String, Map<String, Int>>,
    )

    /** Effort-like titles every Lody adapter may report. */
    private val OwnEffortTitles = mapOf(
        "effort" to R.string.run_config_title_effort,
        "reasoning_effort" to R.string.run_config_title_reasoning_effort,
        "thought_level" to R.string.run_config_title_reasoning_effort,
        "thinking" to R.string.run_config_title_thinking,
        "model" to R.string.run_config_title_model,
    )

    private val Vocabularies = mapOf(
        "claude" to Vocabulary(
            modes = ClaudeModes,
            titles = OwnEffortTitles + ("mode" to R.string.run_config_title_mode),
            values = mapOf("mode" to ClaudeModes, "model" to mapOf("default" to R.string.run_config_value_default)),
        ),
        "codex" to Vocabulary(
            modes = CodexModes,
            titles = OwnEffortTitles + ("mode" to R.string.run_config_title_mode),
            values = mapOf("mode" to CodexModes),
        ),
        "kimi" to Vocabulary(
            modes = KimiModes,
            titles = OwnEffortTitles + ("permission_mode" to R.string.run_config_title_permission),
            values = mapOf("permission_mode" to KimiModes),
        ),
        "pi" to Vocabulary(modes = emptyMap(), titles = OwnEffortTitles, values = emptyMap()),
        "deepseek" to Vocabulary(
            modes = DeepSeekModes,
            titles = OwnEffortTitles + mapOf(
                "mode" to R.string.run_config_title_permission,
                "agent_preset" to R.string.run_config_title_agent_preset,
            ),
            values = mapOf("mode" to DeepSeekModes, "agent_preset" to DeepSeekAgentPresets),
        ),
        "grok" to Vocabulary(
            modes = GrokPermission,
            titles = OwnEffortTitles + mapOf(
                "interaction_mode" to R.string.run_config_title_interaction_mode,
                "permission_mode" to R.string.run_config_title_permission_mode,
            ),
            values = mapOf("interaction_mode" to GrokInteraction, "permission_mode" to GrokPermission),
        ),
    )

    private fun vocabulary(cliType: String?, agentType: String?): Vocabulary? =
        if (cliType == "builtin") agentType?.lowercase()?.let(Vocabularies::get) else null

    private fun Map<String, Int>.lookup(value: String): Int? = get(value) ?: get(normalizePermissionModeId(value))

    private fun isThoughtLevel(configId: String, category: String?): Boolean =
        category == "thought_level" || configId in reasoningEffortOptionKeys()

    private fun isOnOff(optionIds: Collection<String>): Boolean = "on" in optionIds && "off" in optionIds

    /** A Fast config whose values are speed tiers (`off` / `fast` / `ultrafast`) rather than on/off. */
    private fun isSpeedTier(configId: String, optionIds: Collection<String>): Boolean =
        configId == SPEED_CONFIG_ID || (configId in FastModeConfigIds && optionIds.isNotEmpty() && !isOnOff(optionIds))

    /** Title of an ACP config option; [providerTitle] lets the synthesized `Mode` / `Model` translate for any agent. */
    @StringRes
    fun titleRes(
        configId: String,
        cliType: String?,
        agentType: String?,
        providerTitle: String? = null,
        optionIds: Collection<String> = emptyList(),
    ): Int? {
        vocabulary(cliType, agentType)?.titles?.get(configId)?.let { return it }
        return when {
            configId == PLAN_MODE_CONFIG_ID -> R.string.run_config_title_plan
            isSpeedTier(configId, optionIds) -> R.string.run_config_title_speed
            configId in FastModeConfigIds -> R.string.run_config_title_fast_mode
            configId == "mode" && providerTitle == "Mode" -> R.string.run_config_title_mode
            configId == "model" && providerTitle == "Model" -> R.string.run_config_title_model
            else -> null
        }
    }

    /** One value of an ACP select option; [optionIds] are the select's values (for on/off and speed tiers). */
    @StringRes
    fun valueRes(
        configId: String,
        valueId: String,
        cliType: String?,
        agentType: String?,
        category: String? = null,
        optionIds: Collection<String> = emptyList(),
    ): Int? {
        vocabulary(cliType, agentType)?.values?.get(configId)?.lookup(valueId)?.let { return it }
        return when {
            isSpeedTier(configId, optionIds) -> SpeedTiers[valueId]
            isThoughtLevel(configId, category) -> Effort[valueId.lowercase()]
            isOnOff(optionIds) -> OnOff[valueId]
            else -> null
        }
    }

    /** An entry of the agent's mode / permission list (whatever config carries it). */
    @StringRes
    fun modeRes(valueId: String, cliType: String?, agentType: String?): Int? =
        vocabulary(cliType, agentType)?.modes?.lookup(valueId)

    /** A reasoning-effort level: Lody's shared ladder, the same for every agent. */
    @StringRes
    fun effortRes(valueId: String): Int? = Effort[valueId.trim().lowercase()]

    /** A provider preset's mode (Settings › Agents › provider editor). */
    @StringRes
    fun presetModeRes(modeId: String): Int? = PresetModes[modeId]
}

/** Resolves [RunConfigI18n] ids to text, falling back to the provider's own label when unknown. */
class RunConfigLabels(private val text: ((Int) -> String)?) {
    private fun resolve(@StringRes res: Int?, fallback: String): String =
        res?.let { id -> text?.invoke(id) } ?: fallback

    fun title(
        configId: String,
        fallback: String,
        cliType: String?,
        agentType: String?,
        optionIds: Collection<String> = emptyList(),
    ): String = resolve(RunConfigI18n.titleRes(configId, cliType, agentType, fallback, optionIds), fallback)

    fun value(
        configId: String,
        valueId: String,
        fallback: String,
        cliType: String?,
        agentType: String?,
        category: String? = null,
        optionIds: Collection<String> = emptyList(),
    ): String = resolve(RunConfigI18n.valueRes(configId, valueId, cliType, agentType, category, optionIds), fallback)

    fun mode(valueId: String, fallback: String, cliType: String?, agentType: String?): String =
        resolve(RunConfigI18n.modeRes(valueId, cliType, agentType), fallback)

    fun effort(valueId: String, fallback: String = valueId): String = resolve(RunConfigI18n.effortRes(valueId), fallback)

    fun presetMode(modeId: String, fallback: String): String = resolve(RunConfigI18n.presetModeRes(modeId), fallback)

    // Capability-scoped helpers.
    fun mode(capability: CreationCapability?, valueId: String, fallback: String): String =
        mode(valueId, fallback, capability?.cliType, capability?.agentType)

    fun modes(capability: CreationCapability?, options: List<CreationChoice>): List<CreationChoice> =
        options.map { it.copy(name = mode(capability, it.id, it.name)) }

    fun title(capability: CreationCapability?, option: CreationSelectOption): String =
        title(option.id, option.name, capability?.cliType, capability?.agentType, option.options.map { it.id })

    fun title(capability: CreationCapability?, option: CreationConfigOption): String =
        title(option.id, option.name, capability?.cliType, capability?.agentType, option.options)

    fun value(capability: CreationCapability?, option: CreationSelectOption, valueId: String, fallback: String): String =
        value(option.id, valueId, fallback, capability?.cliType, capability?.agentType, option.category, option.options.map { it.id })

    fun choices(capability: CreationCapability?, option: CreationSelectOption): List<CreationChoice> =
        option.options.map { it.copy(name = value(capability, option, it.id, it.name)) }

    companion object {
        /** Keeps every provider label as reported (non-UI callers and tests). */
        val Verbatim = RunConfigLabels(null)
    }
}

/** [RunConfigLabels] bound to the current locale's resources. */
@Composable
fun rememberRunConfigLabels(): RunConfigLabels {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(context, configuration) {
        val resources = context.resources
        RunConfigLabels { id -> resources.getString(id) }
    }
}
