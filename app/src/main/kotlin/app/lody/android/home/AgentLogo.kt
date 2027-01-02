package app.lody.android.home

import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import app.lody.android.R
import app.lody.android.designsystem.LodyIcons

/**
 * Agent provider marks, web `AgentIcon` (iOS `LodyAgentIcon`): builtin and registry agents by
 * their agentType, a terminal for custom commands, and the generic assistant otherwise. The
 * drawables come from the iOS agent SVGs (`scripts/agent-icons.mjs`).
 */
object AgentLogo {
    sealed interface Mark {
        data class Logo(val name: String) : Mark
        data object Terminal : Mark
        data object Generic : Mark
    }

    /** Agent types whose mark has another name (web `AgentIcon`'s special cases). */
    private val aliases = mapOf(
        "antigravity" to "antigravity-acp",
        "claude-p" to "claude",
        "claude-code" to "claude",
        "kimi-code" to "kimi",
        "grok-build" to "grok",
        "pi" to "pi-acp",
        "lody-agent" to "sorbet",
    )

    /** Display names matching iOS `LodyAgentIcon.displayNames`. */
    private val displayNames = mapOf(
        "agoragentic-acp" to "Agoragentic",
        "amp-acp" to "Amp",
        "antigravity" to "Antigravity",
        "antigravity-acp" to "Antigravity",
        "auggie" to "Auggie",
        "autohand" to "Autohand",
        "bub" to "Bub",
        "claude" to "Claude Code",
        "claude-code" to "Claude Code",
        "claude-p" to "Claude Code",
        "cline" to "Cline",
        "codebuddy-code" to "CodeBuddy",
        "codex" to "Codex",
        "cortex-code" to "Cortex Code",
        "cursor" to "Cursor",
        "deepagents" to "DeepAgents",
        "deepseek" to "DeepSeek",
        "devin" to "Devin",
        "dimcode" to "Dimcode",
        "factory-droid" to "Factory Droid",
        "fast-agent" to "Fast Agent",
        "gemini" to "Gemini",
        "github-copilot-cli" to "GitHub Copilot",
        "glm" to "GLM",
        "glm-acp-agent" to "GLM",
        "goose" to "Goose",
        "grok" to "Grok",
        "grok-build" to "Grok",
        "junie" to "Junie",
        "kilo" to "Kilo",
        "kimi" to "Kimi Code",
        "kimi-code" to "Kimi Code",
        "mimo" to "MiMo",
        "minimax" to "MiniMax",
        "minimax-code" to "MiniMax",
        "mistral-vibe" to "Mistral Vibe",
        "openai" to "OpenAI",
        "opencode" to "OpenCode",
        "opencode-v2" to "OpenCode",
        "pi" to "Pi",
        "pi-acp" to "Pi",
        "poolside" to "Poolside",
        "qoder" to "Qoder",
        "qwen-code" to "Qwen Code",
        "sorbet" to "Lody Agent",
    )

    /** Android-owned marks outside the iOS-generated `AgentLogoDrawables` table (such as Lody Agent). */
    private val customDrawables: Map<String, Int> = mapOf(
        "sorbet" to R.drawable.ic_lody_agent,
    )

    /** Resolves a [Mark.Logo] asset name to its drawable resource, or null if unknown. */
    fun drawableRes(name: String): Int? = customDrawables[name] ?: AgentLogoDrawables[name]

    fun mark(cliType: String?, agentType: String?): Mark {
        if (cliType == "custom") return Mark.Terminal
        val type = agentType.orEmpty().trim().lowercase()
        val name = aliases[type] ?: type
        return if (drawableRes(name) != null) Mark.Logo(name) else Mark.Generic
    }

    /** True when the session/provider runs Lody's built-in Lody Agent (`sorbet`). */
    fun isLodyAgent(cliType: String?, agentType: String?): Boolean =
        cliType != "custom" && agentType.orEmpty().trim().lowercase() in setOf("sorbet", "lody-agent")

    /** Display name for an agent, aligned with iOS `LodyAgentIcon.displayName`. */
    fun displayName(cliType: String?, agentType: String?, customLabel: String? = null): String {
        val raw = agentType?.trim().orEmpty()
        if (cliType == "custom" || raw.startsWith("custom-")) {
            return customLabel?.trim()?.takeUnless { it.isEmpty() } ?: "Lody"
        }
        displayNames[raw.lowercase()]?.let { return it }
        if (raw.isNotEmpty()) {
            val joined = raw.split('-', '_')
                .filter { it.isNotEmpty() }
                .joinToString(" ") { part -> part.replaceFirstChar { it.uppercase() } }
            if (joined.isNotBlank()) return joined
        }
        return "Lody"
    }
}

/** The provider's mark, tinted like an icon. */
@Composable
fun AgentMark(cliType: String?, agentType: String?, tint: Color, modifier: Modifier = Modifier) {
    when (val mark = AgentLogo.mark(cliType, agentType)) {
        is AgentLogo.Mark.Logo -> {
            val resId = AgentLogo.drawableRes(mark.name)
            if (resId != null) {
                Icon(painterResource(resId), contentDescription = null, tint = tint, modifier = modifier)
            } else {
                Icon(LodyIcons.Agent, contentDescription = null, tint = tint, modifier = modifier)
            }
        }
        AgentLogo.Mark.Terminal -> Icon(LodyIcons.Terminal, contentDescription = null, tint = tint, modifier = modifier)
        AgentLogo.Mark.Generic -> Icon(LodyIcons.Agent, contentDescription = null, tint = tint, modifier = modifier)
    }
}
