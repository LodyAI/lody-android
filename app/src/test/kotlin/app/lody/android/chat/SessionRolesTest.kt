package app.lody.android.chat

import app.lody.android.create.CreateSessionModel
import app.lody.android.runtime.AgentRole
import app.lody.android.runtime.AgentRoleTarget
import app.lody.android.runtime.CreationAgent
import app.lody.android.runtime.CreationCapability
import app.lody.android.runtime.CreationChoice
import app.lody.android.runtime.RoleRunConfig
import app.lody.android.runtime.RoleSend
import app.lody.android.runtime.RunChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Web's session composer Roles (`selectSessionAgentRoles`, `use-session-agent-role.ts`): only Roles
 * bound to the conversation's own computer and Agent Config, pins applied without changing the
 * agent, and the Role sent only while it is what will run. iOS: `SessionRoles`.
 */
class SessionRolesTest {
    private val pins = RoleRunConfig("gpt", null, mapOf("reasoning_effort" to "high", "fast" to true))
    private fun role(id: String, name: String, machine: String = "m1", config: String = "a1", state: String = "configured", run: RoleRunConfig = RoleRunConfig()) =
        AgentRole(id, name, "🧪", 2, listOf(AgentRoleTarget(machine, config, state, run)))
    private val roles = listOf(
        role("w", "Writer"), role("x", "Other agent", config = "a2"), role("r", "Reviewer", run = pins),
        role("y", "Other machine", machine = "m2"), role("b", "Broken", state = "agentUnavailable"),
    )
    private val online = listOf(CreationAgent("a1", "Codex", "m1", "builtin", "codex"), CreationAgent("a2", "Other", "m1", "builtin", "codex"))
    private val capability = CreationCapability(
        "m1", "builtin", "codex", listOf(CreationChoice("gpt", "GPT"), CreationChoice("mini", "Mini")),
        listOf(CreationChoice("default", "Default")), mapOf("gpt" to listOf("low", "high")), agentConfigId = "a1",
    )
    private val items get() = SessionRoles.items(roles, "m1", "a1", online)
    private val applied = SessionRoles.Choice("gpt", "high", null, mapOf("fast" to true))

    @Test fun onlyRolesBoundToTheConversationsComputerAndAgentConfigAreOffered() {
        assertEquals(listOf("b", "r", "w"), items.map { it.role.id })
        assertEquals(CreateSessionModel.RoleUnavailable.Agent, items[0].unavailable)
        assertNull(items[1].unavailable)
        assertTrue(SessionRoles.items(roles, "m1", "a1", emptyList()).all { it.unavailable != null })
        assertTrue(SessionRoles.items(roles, "m1", null, online).isEmpty())
    }

    @Test fun pickingARoleAppliesOnlyItsPinsTheAgentOffers() {
        val current = SessionRoles.Choice("mini", "low", "default", mapOf("sandbox" to "on"))
        val picked = SessionRoles.apply(items.first { it.role.id == "r" }, current, capability)
        assertEquals("gpt", picked.modelId)
        assertEquals("high", picked.effort)
        assertEquals("default", picked.modeId)
        assertEquals(mapOf("sandbox" to "on", "fast" to true), picked.options)
        val unsupported = SessionRoles.apply(
            SessionRoles.items(listOf(role("u", "U", run = RoleRunConfig("gone", "nope"))), "m1", "a1", online)[0], current, capability,
        )
        assertEquals("mini", unsupported.modelId)
        assertEquals("default", unsupported.modeId)
    }

    @Test fun theShownRoleIsThePickElseTheLatestTurnsWhileItStillApplies() {
        val durable = SessionRoles.Pick.Role("r")
        assertEquals("r", SessionRoles.active(items, null, durable, "a1", applied)?.role?.id)
        assertNull(SessionRoles.active(items, SessionRoles.Pick.None, durable, "a1", applied))
        assertEquals("w", SessionRoles.active(items, SessionRoles.Pick.Role("w"), durable, "a1", applied)?.role?.id)
        assertNull(SessionRoles.active(items, null, durable, "a1", applied.copy(modelId = "mini")))
        assertNull(SessionRoles.active(items, SessionRoles.Pick.Role("b"), null, "a1", SessionRoles.Choice(null, null, null, emptyMap())))
    }

    @Test fun aTurnCarriesTheRoleANoneOnceItDetachesOrNothingWhileUnknown() {
        val durable = SessionRoles.Pick.Role("r")
        val active = SessionRoles.active(items, null, durable, "a1", applied)
        assertEquals(RoleSend.Role("r"), SessionRoles.send(true, active, null, durable))
        assertEquals(RoleSend.None, SessionRoles.send(true, null, null, durable))
        assertEquals(RoleSend.None, SessionRoles.send(true, null, SessionRoles.Pick.None, null))
        assertEquals(RoleSend.Inherit, SessionRoles.send(false, null, null, durable))
        assertEquals(RoleSend.Inherit, SessionRoles.send(true, null, null, null))
    }

    @Test fun theLatestTurnsRoleComesFromTheComposerProjection() {
        assertNull(SessionRoles.durable(RunChoice()))
        assertNull(SessionRoles.durable(null))
        assertEquals(SessionRoles.Pick.None, SessionRoles.durable(RunChoice(roleKnown = true)))
        assertEquals(SessionRoles.Pick.Role("r"), SessionRoles.durable(RunChoice(agentRoleId = "r", roleKnown = true)))
    }

    @Test fun planAndFastSwitchesFollowTheAgentsOptions() {
        val plan = app.lody.android.runtime.CreationConfigOption("collaboration_mode", null, "select", "default", listOf("default", "plan"))
        val fast = app.lody.android.runtime.CreationConfigOption("fast", null, "boolean", false)
        val withSwitches = capability.copy(switches = listOf(plan, fast))
        assertEquals(plan, withSwitches.planSwitch)
        assertEquals(fast, withSwitches.fastSwitch)
        assertEquals(false, withSwitches.switchOn(plan, emptyMap()))
        assertEquals(true, withSwitches.switchOn(plan, mapOf("collaboration_mode" to withSwitches.switchValue(plan, true))))
        assertEquals("default", withSwitches.switchValue(plan, false))
        assertEquals(true, withSwitches.switchValue(fast, true))
        assertNull(capability.planSwitch)

        val claudeRole = role("c", "Claude Reviewer", run = RoleRunConfig("opus", null, mapOf("effort" to "high", "permission_mode" to "auto")))
        val claudeItems = SessionRoles.items(listOf(claudeRole), "m1", "a1", online)
        val picked = SessionRoles.apply(claudeItems.single(), SessionRoles.Choice(null, null, null, emptyMap()), capability.copy(reasoningEffortConfigId = "effort", models = listOf(CreationChoice("opus", "Opus"))))
        assertEquals("high", picked.effort)
        assertEquals("c", SessionRoles.active(claudeItems, null, SessionRoles.Pick.Role("c"), "a1", picked, "effort")?.role?.id)
        assertNull(SessionRoles.active(claudeItems, null, SessionRoles.Pick.Role("c"), "a1", picked.copy(options = mapOf("permission_mode" to "ask")), "effort"))
    }

    @Test fun hydratedSnapshotWithCustomThoughtLevelInOptionsKeepsDurableRoleActive() {
        val leader = role("l", "Leader", run = RoleRunConfig("gemini", "auto", mapOf("thought_level" to "xhigh")))
        val customItems = SessionRoles.items(listOf(leader), "m1", "a1", online)
        val durable = SessionRoles.Pick.Role("l")
        val snapshotChoice = SessionRoles.Choice("gemini", null, "auto", mapOf("thought_level" to "xhigh"))
        val active = SessionRoles.active(customItems, null, durable, "a1", snapshotChoice, "thought_level")
        assertEquals("l", active?.role?.id)
        assertEquals("l", SessionRoles.active(customItems, null, durable, "a1", snapshotChoice, effortId = null)?.role?.id)
        assertEquals(RoleSend.Role("l"), SessionRoles.send(true, active, null, durable))

        val editedEffort = snapshotChoice.copy(effort = "high")
        assertNull(SessionRoles.active(customItems, null, durable, "a1", editedEffort, "thought_level"))
        assertEquals(RoleSend.None, SessionRoles.send(true, null, null, durable))

        val wrongCustom = snapshotChoice.copy(options = mapOf("thought_level" to "high"))
        assertNull(SessionRoles.active(customItems, null, durable, "a1", wrongCustom, "thought_level"))
    }

    @Test fun draftTabOffersEveryRoleOnTheComputerAndUnlocksMachineAgents() {
        val claude = CreationAgent("a2", "Claude Code", "m1", "builtin", "claude")
        val machineAgents = listOf(online[0], claude)
        val draftRoles = SessionRoles.machineItems(roles, "m1", machineAgents)
        assertEquals(listOf("b", "x", "r", "w"), draftRoles.map { it.role.id })
        assertNull(draftRoles.first { it.role.id == "x" }.unavailable)

        // Cross-agent Role only activates once the draft Tab switches to that Role's Agent Config.
        assertNull(SessionRoles.active(draftRoles, SessionRoles.Pick.Role("x"), null, "a1", SessionRoles.Choice(null, null, null, emptyMap())))
        assertEquals("x", SessionRoles.active(draftRoles, SessionRoles.Pick.Role("x"), null, "a2", SessionRoles.Choice(null, null, null, emptyMap()))?.role?.id)

        // Unsent draft Tab lists every online agent on the computer; existing conversations stay locked to one.
        val draftOptions = sessionAgentPickerOptions(
            isDraftTab = true,
            machineAgents = machineAgents,
            currentAgentId = "a1",
            fallbackName = "Codex",
            fallbackCliType = "builtin",
            fallbackAgentType = "codex",
        )
        assertEquals(listOf("a1", "a2"), draftOptions.map { it.id })
        assertEquals("a1", draftOptions.first { it.selected }.id)
        assertTrue(draftOptions.none { it.disabled })

        // If the inherited parent agent is offline while other agents on the machine are online, keep it shown as disabled selected alongside switchable online agents.
        val offlineParentOptions = sessionAgentPickerOptions(
            isDraftTab = true,
            machineAgents = listOf(claude),
            currentAgentId = "a1",
            fallbackName = "Codex",
            fallbackCliType = "builtin",
            fallbackAgentType = "codex",
        )
        assertEquals(listOf("a1", "a2"), offlineParentOptions.map { it.id })
        assertTrue(offlineParentOptions[0].selected && offlineParentOptions[0].disabled)
        assertTrue(!offlineParentOptions[1].selected && !offlineParentOptions[1].disabled)

        val lockedOptions = sessionAgentPickerOptions(
            isDraftTab = false,
            machineAgents = machineAgents,
            currentAgentId = "a1",
            fallbackName = "Codex",
            fallbackCliType = "builtin",
            fallbackAgentType = "codex",
        )
        assertEquals(listOf("a1"), lockedOptions.map { it.id })
    }
}
