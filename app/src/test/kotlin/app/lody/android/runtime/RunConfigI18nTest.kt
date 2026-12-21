package app.lody.android.runtime

import app.lody.android.R
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class RunConfigI18nTest {
    private val labels = RunConfigLabels { id -> "#$id" }
    private fun t(id: Int) = "#$id"

    @Test fun ownAgentsTranslateTheirModesById() {
        assertEquals(R.string.run_config_permission_manual, RunConfigI18n.modeRes("default", "builtin", "claude"))
        assertEquals(R.string.run_config_permission_accept_edits, RunConfigI18n.modeRes("acceptEdits", "builtin", "claude"))
        assertEquals(R.string.run_config_permission_accept_edits, RunConfigI18n.modeRes("accept-edits", "builtin", "claude"))
        assertEquals(R.string.run_config_permission_bypass, RunConfigI18n.modeRes("bypassPermissions", "builtin", "claude"))
        assertEquals(R.string.run_config_permission_dont_ask, RunConfigI18n.modeRes("dontAsk", "builtin", "Claude"))
        assertEquals(R.string.run_config_title_plan, RunConfigI18n.modeRes("plan", "builtin", "claude"))
        assertEquals(R.string.run_config_permission_auto, RunConfigI18n.modeRes("auto", "builtin", "claude"))

        assertEquals(R.string.run_config_permission_read_only, RunConfigI18n.modeRes("read-only", "builtin", "codex"))
        assertEquals(R.string.run_config_permission_agent, RunConfigI18n.modeRes("agent", "builtin", "codex"))
        assertEquals(R.string.run_config_permission_auto_review, RunConfigI18n.modeRes("agent-auto-review", "builtin", "codex"))
        assertEquals(R.string.run_config_permission_full_access, RunConfigI18n.modeRes("agent-full-access", "builtin", "codex"))

        assertEquals(R.string.run_config_value_default, RunConfigI18n.modeRes("default", "builtin", "kimi"))
        assertEquals(R.string.run_config_permission_yolo, RunConfigI18n.modeRes("yolo", "builtin", "kimi"))

        assertEquals(R.string.run_config_permission_workspace_write, RunConfigI18n.modeRes("workspace-write", "builtin", "deepseek"))
        assertEquals(R.string.run_config_permission_full_access, RunConfigI18n.modeRes("danger-full-access", "builtin", "deepseek"))

        assertEquals(R.string.run_config_grok_permission_always_approve, RunConfigI18n.modeRes("always-approve", "builtin", "grok"))
    }

    @Test fun registryCustomAndUnknownIdsStayVerbatim() {
        assertNull(RunConfigI18n.modeRes("default", "registry", "claude"))
        assertNull(RunConfigI18n.modeRes("auto", "custom", "kimi"))
        assertNull(RunConfigI18n.modeRes("auto", null, "kimi"))
        assertNull(RunConfigI18n.modeRes("read-only", "builtin", "claude"))
        assertNull(RunConfigI18n.modeRes("yolo", "builtin", "pi"))
        assertNull(RunConfigI18n.modeRes("anything", "builtin", "codex"))
        assertNull(RunConfigI18n.titleRes("custom_switch", "builtin", "claude", "Custom switch"))
        assertNull(RunConfigI18n.titleRes("mode", "registry", "devin", "Session mode"))
        assertNull(RunConfigI18n.valueRes("model", "opus", "builtin", "claude"))
        assertNull(RunConfigI18n.effortRes("turbo"))

        assertEquals("Session mode", labels.title("mode", "Session mode", "registry", "devin"))
        assertEquals("Ludicrous", labels.mode("ludicrous", "Ludicrous", "builtin", "claude"))
        assertEquals("turbo", labels.effort("turbo"))
        assertEquals("Fancy", RunConfigLabels.Verbatim.mode("default", "Fancy", "builtin", "claude"))
    }

    @Test fun titlesFollowTheAgentVocabulary() {
        assertEquals(R.string.run_config_title_mode, RunConfigI18n.titleRes("mode", "builtin", "claude"))
        assertEquals(R.string.run_config_title_permission, RunConfigI18n.titleRes("mode", "builtin", "deepseek"))
        assertEquals(R.string.run_config_title_permission, RunConfigI18n.titleRes("permission_mode", "builtin", "kimi"))
        assertEquals(R.string.run_config_title_permission_mode, RunConfigI18n.titleRes("permission_mode", "builtin", "grok"))
        assertEquals(R.string.run_config_title_interaction_mode, RunConfigI18n.titleRes("interaction_mode", "builtin", "grok"))
        assertEquals(R.string.run_config_title_agent_preset, RunConfigI18n.titleRes("agent_preset", "builtin", "deepseek"))
        assertEquals(R.string.run_config_title_effort, RunConfigI18n.titleRes("effort", "builtin", "claude"))
        assertEquals(R.string.run_config_title_reasoning_effort, RunConfigI18n.titleRes("reasoning_effort", "builtin", "codex"))
        assertEquals(R.string.run_config_title_reasoning_effort, RunConfigI18n.titleRes("thought_level", "builtin", "pi"))
        assertEquals(R.string.run_config_title_thinking, RunConfigI18n.titleRes("thinking", "builtin", "kimi"))
        assertNull(RunConfigI18n.titleRes("thinking", "registry", "kimi"))
    }

    @Test fun lodyOwnedTitlesTranslateForEveryAgent() {
        assertEquals(R.string.run_config_title_plan, RunConfigI18n.titleRes("plan_mode", "registry", "x"))
        assertEquals(R.string.run_config_title_fast_mode, RunConfigI18n.titleRes("fast-mode", "registry", "x"))
        assertEquals(R.string.run_config_title_fast_mode, RunConfigI18n.titleRes("fast", "custom", "x", optionIds = listOf("on", "off")))
        assertEquals(R.string.run_config_title_speed, RunConfigI18n.titleRes("fast", "custom", "x", optionIds = listOf("off", "fast", "ultrafast")))
        assertEquals(R.string.run_config_title_speed, RunConfigI18n.titleRes("speed", null, null))
        // The synthesized legacy names translate; a provider's own wording does not.
        assertEquals(R.string.run_config_title_mode, RunConfigI18n.titleRes("mode", "registry", "x", "Mode"))
        assertEquals(R.string.run_config_title_model, RunConfigI18n.titleRes("model", "registry", "x", "Model"))
        assertNull(RunConfigI18n.titleRes("model", "registry", "x", "LLM"))
    }

    @Test fun selectValuesUseAgentTablesThenSharedVocabulary() {
        assertEquals(R.string.run_config_agent_preset_cordis, RunConfigI18n.valueRes("agent_preset", "cordis", "builtin", "deepseek"))
        assertEquals(R.string.run_config_agent_preset_ptc, RunConfigI18n.valueRes("agent_preset", "ptc", "builtin", "deepseek"))
        assertEquals(R.string.run_config_grok_interaction_ask, RunConfigI18n.valueRes("interaction_mode", "ask", "builtin", "grok"))
        assertEquals(R.string.run_config_grok_permission_ask, RunConfigI18n.valueRes("permission_mode", "ask", "builtin", "grok"))
        assertEquals(R.string.run_config_value_default, RunConfigI18n.valueRes("model", "default", "builtin", "claude"))
        assertEquals(R.string.run_config_permission_dont_ask, RunConfigI18n.valueRes("mode", "dontAsk", "builtin", "claude"))
        // Effort ladders, on/off selects and speed tiers are shared across agents.
        assertEquals(R.string.run_config_effort_xhigh, RunConfigI18n.valueRes("reasoning_effort", "xhigh", "registry", "x"))
        assertEquals(R.string.run_config_effort_high, RunConfigI18n.valueRes("depth", "high", "registry", "x", category = "thought_level"))
        assertEquals(R.string.run_config_value_off, RunConfigI18n.valueRes("thinking", "off", "registry", "x"))
        assertEquals(R.string.run_config_value_on, RunConfigI18n.valueRes("behavior:x", "on", "custom", "x", optionIds = listOf("on", "off")))
        assertNull(RunConfigI18n.valueRes("behavior:x", "on", "custom", "x", optionIds = listOf("on", "maybe")))
        assertEquals(R.string.run_config_speed_standard, RunConfigI18n.valueRes("fast", "off", "builtin", "codex", optionIds = listOf("off", "fast", "ultrafast")))
        assertEquals(R.string.run_config_speed_ultrafast, RunConfigI18n.valueRes("speed", "ultrafast", null, null))
    }

    @Test fun effortLadderCoversEveryLevel() {
        val expected = mapOf(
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
        expected.forEach { (id, res) -> assertEquals(id, res, RunConfigI18n.effortRes(id)) }
        assertEquals(R.string.run_config_effort_high, RunConfigI18n.effortRes("High"))
    }

    @Test fun capabilityLabelsLocalizeKnownIdsAndKeepProviderNamesOtherwise() {
        val cap = CreationCapability(
            machineId = "m", cliType = "builtin", agentType = "claude",
            models = emptyList(), modes = listOf(CreationChoice("default", "Default"), CreationChoice("x-custom", "Custom mode")),
            efforts = emptyMap(),
            effortOption = CreationSelectOption("effort", "Effort", "thought_level", null, listOf(CreationChoice("high", "High"), CreationChoice("turbo", "Turbo"))),
        )
        assertEquals(t(R.string.run_config_effort_high), cap.effortLabel("high", labels))
        assertEquals("Turbo", cap.effortLabel("turbo", labels))
        assertEquals("High", cap.effortLabel("high"))
        assertEquals(
            listOf(CreationChoice("default", t(R.string.run_config_permission_manual)), CreationChoice("x-custom", "Custom mode")),
            labels.modes(cap, cap.modes),
        )
        val registry = cap.copy(cliType = "registry")
        assertEquals(registry.modes, labels.modes(registry, registry.modes))
    }

    @Test fun presetModesTranslateKnownIds() {
        assertEquals(R.string.run_config_value_default, RunConfigI18n.presetModeRes("default"))
        assertEquals(R.string.run_config_preset_mode_pay_as_you_go, RunConfigI18n.presetModeRes("pay-as-you-go"))
        assertNull(RunConfigI18n.presetModeRes("token-plan"))
    }

    @Test fun everyRunConfigKeyExistsInAllLocalesWithSameArgs() {
        val folders = listOf("values", "values-b+zh+Hans", "values-b+zh+Hant", "values-ja", "values-ko", "values-es", "values-fr", "values-ru")
        val entry = Regex("""<string name="((?:run_config|e2ee_event)_[a-z_]+)">(.*?)</string>""")
        val arg = Regex("""%\d+\$[sd]""")
        val tables = folders.associateWith { folder ->
            entry.findAll(File("src/main/res/$folder/strings.xml").readText()).associate { it.groupValues[1] to it.groupValues[2] }
        }
        val base = tables.getValue("values")
        assertTrue(base.size > 60)
        for ((folder, table) in tables) {
            assertEquals(folder, base.keys, table.keys)
            for ((key, value) in table) {
                assertTrue("$folder/$key is blank", value.isNotBlank())
                assertEquals("$folder/$key", arg.findAll(base.getValue(key)).map { it.value }.toList(), arg.findAll(value).map { it.value }.toList())
            }
        }
    }
}
