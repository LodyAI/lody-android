package app.lody.android.chat

import app.lody.android.runtime.CreationCapability
import app.lody.android.runtime.CreationConfigOption
import app.lody.android.runtime.PermissionOption
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.SessionMessage
import app.lody.android.runtime.ToolPermission
import app.lody.android.runtime.TurnItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionAndPlanDecisionTest {
    @Test fun extractorFindsThinkAskUserQuestionAndDetectsShowsPlan() {
        val thinkQuestion = TurnItem.Tool(
            id = "q-1",
            kind = "think",
            title = "Need input",
            status = "pending",
            permission = ToolPermission("req-1", pending = true, options = emptyList(), question = true),
        )
        val extracted = PendingPermissionExtractor.first(
            listOf(SessionMessage(id = "a-1", role = "assistant", text = "", streaming = false, items = listOf(thinkQuestion))),
        )
        assertNotNull(extracted)
        assertEquals("ask_user_question", extracted!!.kind)
        assertFalse(extracted.showsPlan)

        val switchWithCarriedPlan = TurnItem.Tool(
            id = "sw-1",
            kind = "switch_mode",
            title = "Approve plan",
            status = "pending",
            plan = "## Plan",
            permission = ToolPermission("req-2", pending = true, options = emptyList()),
        )
        assertTrue(
            PendingPermissionExtractor.first(
                listOf(SessionMessage(id = "a-2", role = "assistant", text = "", streaming = false, items = listOf(switchWithCarriedPlan))),
            )!!.showsPlan,
        )

        val switchWithProposedPlan = TurnItem.Tool(
            id = "sw-2",
            kind = "switch_mode",
            title = "Approve plan",
            status = "pending",
            plan = null,
            permission = ToolPermission("req-3", pending = true, options = emptyList()),
        )
        assertTrue(
            PendingPermissionExtractor.first(
                listOf(
                    SessionMessage(
                        id = "a-3",
                        role = "assistant",
                        text = "",
                        streaming = false,
                        items = listOf(TurnItem.ProposedPlan("p-1", "## Plan"), switchWithProposedPlan),
                    ),
                ),
            )!!.showsPlan,
        )
    }

    @Test fun permissionGateSuppressesDismissedRequestIdButAllowsNewRequestId() {
        var gate = SessionPermissionGate(scopeKey = "scope-1")
        assertTrue(gate.shouldAutoOpen("req-1"))

        gate = gate.opened(automatically = true, requestId = "req-1", scope = "scope-1")
        assertFalse(gate.shouldAutoOpen("req-1"))

        gate = gate.closed(cancelled = true, currentRequestId = "req-1")
        assertFalse("Dismissed requestId stays suppressed for this visit", gate.shouldAutoOpen("req-1"))
        assertTrue("New requestId can still auto-open", gate.shouldAutoOpen("req-2"))

        gate = gate.opened(automatically = true, requestId = "req-2", scope = "scope-1")
        gate = gate.closed(answeredRequestId = "req-2")
        assertFalse("Answered requestId stays suppressed", gate.shouldAutoOpen("req-2"))

        gate = gate.unanswered("req-2")
        assertFalse("A lost answer can be given again", "req-2" in gate.answeredRequestIds)
        assertFalse("but the sheet does not open by itself", gate.shouldAutoOpen("req-2"))
    }

    @Test fun codexPlanExtractorAndDecisionStateMachine() {
        val plan = TurnItem.ProposedPlan(
            id = "p-1",
            markdown = "## Do work",
            streaming = false,
            status = "completed",
            isLatest = true,
            turnId = "turn-1",
        )
        val assistantMsg = SessionMessage(id = "a-1", role = "assistant", text = "", streaming = false, items = listOf(plan))
        val target = CodexPlanDecisionExtractor.latestCompleted(listOf(assistantMsg))
        assertEquals(CodexPlanTarget("a-1", "p-1", "turn-1"), target)

        // Followed by a user turn -> consumed.
        assertNull(
            CodexPlanDecisionExtractor.latestCompleted(
                listOf(assistantMsg, SessionMessage(id = "u-2", role = "user", text = "ok", streaming = false)),
            ),
        )

        // Turn with switch_mode permission -> not a Codex idle decision.
        val withSwitchMode = assistantMsg.copy(
            items = listOf(
                plan,
                TurnItem.Tool("sw", "switch_mode", "Approve", "pending", permission = ToolPermission("r", true, emptyList())),
            ),
        )
        assertNull(CodexPlanDecisionExtractor.latestCompleted(listOf(withSwitchMode)))

        val holders = ChatDecisionHolders(RuntimeScope("account", "workspace"))
        fun actions(enabled: Boolean) = buildCodexPlanDecisionActions(
            holders, enabled, emptyList(), submit = { error("disabled") }, retry = { error("no failed input") },
        )
        assertNull(actions(true).state)
        actions(true).onExecute()
        holders.codexPlanTarget = target
        assertNull(actions(false).state)
        actions(false).onExecute()
        val available = actions(true)
        assertTrue(available.state!!.enabled)
        available.onDiscuss()
        available.onExecute()
        assertNull(actions(true).state)
        holders.codexPlanTarget = CodexPlanTarget("a-1", "p-1", "turn-2")
        assertTrue(actions(true).state!!.enabled)
    }

    @Test fun disablePlanModeConfigSwitchesPlanOff() {
        val cap = CreationCapability(
            machineId = "m-1",
            cliType = "builtin",
            agentType = "codex",
            models = emptyList(),
            modes = emptyList(),
            efforts = emptyMap(),
            switches = listOf(
                CreationConfigOption(
                    id = "collaboration_mode",
                    category = "collaboration_mode",
                    type = "select",
                    currentValue = "plan",
                    options = listOf("default", "plan"),
                    name = "Mode",
                ),
            ),
        )
        val out = disablePlanModeConfig(cap, mapOf("collaboration_mode" to "plan", "plan_mode" to true))
        assertEquals("default", out["collaboration_mode"])
        assertEquals(false, out["plan_mode"])
    }

    @Test fun unreadAnchorAllowsInlinePlanApprovalJump() {
        val trackerWithoutPlan = UnreadEntryAnchorTracker(initiallyUnread = true)
        assertTrue(trackerWithoutPlan.consumeInitialPermissionSuppression(hasInlinePlanApproval = false))

        val trackerWithPlan = UnreadEntryAnchorTracker(initiallyUnread = true)
        assertFalse(trackerWithPlan.consumeInitialPermissionSuppression(hasInlinePlanApproval = true))
        assertFalse(trackerWithPlan.active)
    }

    @Test fun inlinePlanApprovalRequiresCarriedOrSeparatePlan() {
        val bareSwitchMode = TurnItem.Tool(
            id = "sw-bare",
            kind = "switch_mode",
            title = "Switch mode",
            status = "pending",
            plan = null,
            permission = ToolPermission("req-bare", pending = true, options = emptyList()),
        )
        val bareEntry = ChatEntry.Assistant(
            id = "a-bare",
            layout = TurnLayout.build("a-bare", listOf(bareSwitchMode), finished = false),
            prose = emptyMap(),
            who = TurnIdentity("Codex"),
            worked = "",
        )
        assertFalse(PendingPermissionExtractor.hasInlinePlanApproval(listOf(bareEntry)))
        assertFalse(
            PendingPermissionExtractor.first(
                listOf(SessionMessage(id = "a-bare", role = "assistant", text = "", streaming = false, items = listOf(bareSwitchMode))),
            )!!.showsPlan,
        )

        val carriedSwitchMode = bareSwitchMode.copy(id = "sw-carried", plan = "## Plan")
        val carriedEntry = ChatEntry.Assistant(
            id = "a-carried",
            layout = TurnLayout.build("a-carried", listOf(carriedSwitchMode), finished = false),
            prose = emptyMap(),
            who = TurnIdentity("Claude"),
            worked = "",
        )
        assertTrue(PendingPermissionExtractor.hasInlinePlanApproval(listOf(carriedEntry)))

        val separateEntry = ChatEntry.Assistant(
            id = "a-sep",
            layout = TurnLayout.build("a-sep", listOf(TurnItem.ProposedPlan("p-1", "## Plan"), bareSwitchMode), finished = false),
            prose = emptyMap(),
            who = TurnIdentity("Codex"),
            worked = "",
        )
        assertTrue(PendingPermissionExtractor.hasInlinePlanApproval(listOf(separateEntry)))
    }

    @Test fun answeredTurnIdsMarksOnlyUserTurnsWithAssistantReplies() {
        fun message(id: String, role: String) = SessionMessage(id = id, role = role, text = "", streaming = false)
        val user1 = message("u-1", "user")
        val assistant1 = message("a-1", "assistant")
        val user2 = message("u-2", "user")
        val assistant2 = message("a-2", "assistant")

        assertEquals(setOf("u-1"), answeredTurnIds(listOf(user1, assistant1)))
        assertEquals(
            "A trailing user turn without a reply is not answered",
            setOf("u-1"),
            answeredTurnIds(listOf(user1, assistant1, user2)),
        )
        assertEquals(
            setOf("u-1", "u-2"),
            answeredTurnIds(listOf(user1, assistant1, user2, assistant2)),
        )
        assertEquals(emptySet<String>(), answeredTurnIds(emptyList()))
        assertEquals("No assistant reply", emptySet<String>(), answeredTurnIds(listOf(user1)))
        assertEquals("Only user turns", emptySet<String>(), answeredTurnIds(listOf(user1, user2)))
        assertEquals("Only assistant turns", emptySet<String>(), answeredTurnIds(listOf(assistant1)))
    }
}
