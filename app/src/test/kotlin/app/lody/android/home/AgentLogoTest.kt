package app.lody.android.home

import app.lody.android.R
import app.lody.android.home.AgentLogo.Mark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLogoTest {
    @Test fun builtinAndRegistryAgentsUseTheirProviderMark() {
        assertEquals(Mark.Logo("antigravity-acp"), AgentLogo.mark("builtin", "antigravity"))
        assertEquals(Mark.Logo("antigravity-acp"), AgentLogo.mark("registry", "antigravity-acp"))
        assertEquals(Mark.Logo("antigravity-acp"), AgentLogo.mark(null, "antigravity"))
        assertEquals(Mark.Logo("claude"), AgentLogo.mark("builtin", "claude"))
        assertEquals(Mark.Logo("codex"), AgentLogo.mark("builtin", "codex"))
        assertEquals(Mark.Logo("pi-acp"), AgentLogo.mark("builtin", "pi"))
        assertEquals(Mark.Logo("claude"), AgentLogo.mark("registry", "claude-p"))
        assertEquals(Mark.Logo("cursor"), AgentLogo.mark("registry", "cursor"))
        assertEquals(Mark.Logo("grok"), AgentLogo.mark("registry", "grok-build"))
        assertEquals(Mark.Logo("sorbet"), AgentLogo.mark("builtin", "sorbet"))
        assertEquals(Mark.Logo("sorbet"), AgentLogo.mark("registry", "lody-agent"))
        assertEquals(R.drawable.ic_lody_agent, AgentLogo.drawableRes("sorbet"))
        assertTrue(AgentLogo.isLodyAgent("builtin", "sorbet"))
        assertTrue(AgentLogo.isLodyAgent("registry", "lody-agent"))
        assertFalse(AgentLogo.isLodyAgent("builtin", "claude"))
        assertFalse(AgentLogo.isLodyAgent("custom", "sorbet"))
    }

    @Test fun customCommandsShowATerminalAndUnknownAgentsTheGenericMark() {
        assertEquals(Mark.Terminal, AgentLogo.mark("custom", "3f2a-uuid"))
        assertEquals(Mark.Terminal, AgentLogo.mark("custom", "antigravity"))
        assertEquals(Mark.Generic, AgentLogo.mark("registry", "something-new"))
        assertEquals(Mark.Generic, AgentLogo.mark(null, null))
    }

    @Test fun displayNameMapsBuiltinsAndNeverEchoesCustomId() {
        assertEquals("Claude Code", AgentLogo.displayName("builtin", "claude-code"))
        assertEquals("Codex", AgentLogo.displayName("builtin", "codex"))
        assertEquals("Lody Agent", AgentLogo.displayName("builtin", "sorbet"))
        assertEquals("Kimi Code", AgentLogo.displayName("registry", "kimi-code"))
        assertEquals("Something New", AgentLogo.displayName("registry", "something_new"))
        assertEquals("Custom", AgentLogo.displayName("custom", "3f2a-uuid", customLabel = "Custom"))
        assertEquals("Custom", AgentLogo.displayName("registry", "custom-abc123", customLabel = "Custom"))
        assertEquals("Lody", AgentLogo.displayName("custom", "custom-abc123", customLabel = null))
        assertEquals("Lody", AgentLogo.displayName(null, null))
    }
}
