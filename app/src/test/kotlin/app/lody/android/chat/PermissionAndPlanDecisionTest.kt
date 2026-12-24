package app.lody.android.chat

import app.lody.android.runtime.CreationCapability
import app.lody.android.runtime.CreationConfigOption
import app.lody.android.runtime.PermissionOption
import app.lody.android.runtime.RoleSend
import app.lody.android.runtime.RuntimeResult
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.SendTextRequest
import app.lody.android.runtime.SessionMessage
import app.lody.android.runtime.ToolPermission
import app.lody.android.runtime.TurnItem
import app.lody.android.runtime.TurnRunConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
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

        var state = CodexPlanDecisionState()
        state = state.beginExecute(target, enabled = true, sendId = "send-1")!!
        assertTrue(state.pending)
        assertEquals("pending", state.uiState(target, enabled = true)?.phase)
        val pendingDismiss = state.dismiss(target, enabled = true)
        assertTrue("Pending send cannot be dismissed", pendingDismiss.pending)
        assertEquals("pending", pendingDismiss.uiState(target, enabled = true)?.phase)

        state = state.finishExecute("send-1", "not_sent")
        val failedUi = state.uiState(target, enabled = true)
        assertEquals("failed", failedUi?.phase)
        assertTrue("Failed Execute is retryable", failedUi!!.enabled)
        assertTrue("Failed decision can still be dismissed", failedUi.discussEnabled)

        // Retry after failure -> accepted hides decision bar.
        state = state.beginExecute(target, enabled = true, sendId = "send-2")!!
        state = state.finishExecute("send-2", "accepted")
        assertNull(state.uiState(target, enabled = true))

        // Discuss dismisses.
        val discussed = CodexPlanDecisionState().dismiss(target, enabled = true)
        assertNull(discussed.uiState(target, enabled = true))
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

    @Test fun codexPlanUnknownPhaseKeepsTargetUntilAnsweredTurnArrives() {
        val target = CodexPlanTarget("a-1", "p-1", "turn-1")
        val state = CodexPlanDecisionState()
            .beginExecute(target, enabled = true, sendId = "send-unknown")!!
            .finishExecute("send-unknown", "unknown")

        val whileUnanswered = state.uiState(target = null, enabled = false, answeredTurnIds = emptySet())
        assertNotNull("Unknown outcome stays visible until reply arrives", whileUnanswered)
        assertEquals("unknown", whileUnanswered!!.phase)
        assertFalse(whileUnanswered.enabled)
        assertTrue("Unknown outcome keeps Continue discussing available", whileUnanswered.discussEnabled)

        val withTarget = state.uiState(target = target, enabled = true, answeredTurnIds = emptySet())
        assertNotNull(withTarget)
        assertEquals("unknown", withTarget!!.phase)
        assertFalse("Unknown keeps Execute disabled", withTarget.enabled)
        assertTrue(withTarget.discussEnabled)

        // Dismiss exits unknown even when the target is gone or sending is disabled.
        val dismissedWithoutTarget = state.dismiss(target = null, enabled = false)
        assertNull(
            "Dismissing unknown with no target clears the footer",
            dismissedWithoutTarget.uiState(target = null, enabled = false, answeredTurnIds = emptySet()),
        )
        val dismissedWithTarget = state.dismiss(target = target, enabled = false)
        assertNull(
            "Dismissing unknown with a target clears the footer",
            dismissedWithTarget.uiState(target = target, enabled = true, answeredTurnIds = emptySet()),
        )

        val afterAnswered = state.uiState(target = null, enabled = false, answeredTurnIds = setOf("send-unknown"))
        assertNull("Answered turn clears unknown outcome", afterAnswered)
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

    @Test fun finishExecuteMapsResultStatesAndIgnoresMismatchedSendId() {
        val target = CodexPlanTarget("a-1", "p-1", "turn-1")
        fun pending(sendId: String) = CodexPlanDecisionState().beginExecute(target, enabled = true, sendId = sendId)!!

        val mappings = listOf(
            "accepted" to "accepted",
            "uploaded" to "accepted",
            "queued" to "accepted",
            "not_sent" to "failed",
            "unknown" to "unknown",
            null to "unknown",
            "other" to "unknown",
        )
        for ((resultState, expected) in mappings) {
            val finished = pending("send-1").finishExecute("send-1", resultState)
            assertEquals("result $resultState", expected, finished.attempt?.phase)
            if (expected == "accepted") {
                assertNull("Accepted hides the decision", finished.uiState(target, enabled = true))
            } else {
                val ui = finished.uiState(target, enabled = true)
                assertNotNull(ui)
                assertEquals(expected, ui!!.phase)
            }
        }

        val stillPending = pending("send-1")
        assertEquals(
            "A mismatched sendId does not change the attempt",
            stillPending,
            stillPending.finishExecute("send-other", "not_sent"),
        )
        assertTrue(stillPending.finishExecute("send-other", "accepted").pending)
        assertEquals(
            "No attempt ignores finishExecute",
            CodexPlanDecisionState(),
            CodexPlanDecisionState().finishExecute("send-1", "accepted"),
        )
    }

    private fun codexPlanCapability() = CreationCapability(
        machineId = "machine-1",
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

    private fun buildCodexActions(
        coroutines: CoroutineScope,
        scope: RuntimeScope,
        holders: ChatDecisionHolders,
        enabled: Boolean = true,
        onBeforeSend: () -> Unit = {},
        sendTurn: suspend (RuntimeScope, SendTextRequest) -> RuntimeResult.Sent,
        onSubmitted: () -> Unit = {},
    ) = buildCodexPlanDecisionActions(
        coroutines = coroutines,
        executePrompt = "Execute the plan",
        scope = scope,
        sessionId = "session-1",
        holders = holders,
        enabled = enabled,
        machineId = "machine-1",
        cliType = "builtin",
        agentType = "codex",
        resume = "resume-1",
        agentConfigId = "agent-config-1",
        switchAgent = true,
        capability = codexPlanCapability(),
        composerConfig = SessionComposerConfigState(),
        pendingOverride = TurnRunConfig(configOptionValues = mapOf("collaboration_mode" to "plan")),
        roleSend = RoleSend.Role("role-1"),
        mcpServerIds = listOf("mcp-1"),
        onBeforeSend = onBeforeSend,
        sendTurn = sendTurn,
        onSubmitted = onSubmitted,
    )

    @Test fun buildCodexPlanDecisionActionsSendsExactRequestAndMapsEveryOutcome() = runTest {
        val scope = RuntimeScope("account", "workspace")
        val target = CodexPlanTarget("a-1", "p-1", "turn-1")
        val outcomes = listOf(
            "accepted" to "accepted",
            "uploaded" to "accepted",
            "queued" to "accepted",
            "not_sent" to "failed",
            "unknown" to "unknown",
        )
        for ((resultState, expectedPhase) in outcomes) {
            val holders = ChatDecisionHolders(scope)
            holders.codexPlanTarget = target
            val requests = mutableListOf<Pair<RuntimeScope, SendTextRequest>>()
            var beforeCalls = 0
            var submittedCalls = 0
            val actions = buildCodexActions(
                coroutines = this,
                scope = scope,
                holders = holders,
                onBeforeSend = { beforeCalls++ },
                sendTurn = { runtimeScope, request ->
                    requests += runtimeScope to request
                    RuntimeResult.Sent(resultState)
                },
                onSubmitted = { submittedCalls++ },
            )
            val initial = actions.state
            assertNotNull("Enabled idle plan offers a decision", initial)
            assertEquals("", initial!!.phase)
            assertTrue(initial.enabled)
            assertTrue(initial.discussEnabled)

            actions.onExecute()
            assertEquals("onBeforeSend runs synchronously with execution", 1, beforeCalls)
            assertTrue("State enters pending before the coroutine runs", holders.codexPlanState.pending)
            assertTrue("sendTurn is not called synchronously", requests.isEmpty())
            advanceUntilIdle()
            assertEquals("One turn is sent", 1, requests.size)
            assertEquals(1, beforeCalls)

            val (requestScope, request) = requests.single()
            assertEquals(scope, requestScope)
            assertEquals("session-1", request.sessionId)
            assertEquals("Execute the plan", request.text)
            assertEquals("machine-1", request.machineId)
            assertEquals("builtin", request.cliType)
            assertEquals("codex", request.agentType)
            assertEquals("resume-1", request.resume)
            assertEquals("agent-config-1", request.agentConfigId)
            assertTrue(request.switchAgent)
            assertFalse(request.queue)
            assertFalse(request.guide)
            assertEquals(RoleSend.Role("role-1"), request.role)
            assertEquals(listOf("mcp-1"), request.mcpServerIds)
            assertTrue("turnId is the stable decision sendId", request.turnId.isNotBlank())
            assertEquals(request.turnId, holders.codexPlanState.attempt?.sendId)
            assertEquals(
                "Plan mode is switched off in the send config",
                "default",
                request.runConfig.configOptionValues["collaboration_mode"],
            )
            assertEquals("phase for $resultState", expectedPhase, holders.codexPlanState.attempt?.phase)
            assertEquals(
                "only successful outcomes call onSubmitted",
                if (resultState in setOf("accepted", "uploaded", "queued")) 1 else 0,
                submittedCalls,
            )
            when (expectedPhase) {
                "accepted" -> assertNull(
                    "Accepted outcome hides the decision footer",
                    holders.codexPlanState.uiState(target, enabled = true),
                )
                "failed" -> {
                    val failed = holders.codexPlanState.uiState(target, enabled = true)
                    assertNotNull(failed)
                    assertEquals("failed", failed!!.phase)
                    assertTrue(failed.enabled)
                    assertTrue(failed.discussEnabled)
                }
                else -> {
                    val unknown = holders.codexPlanState.uiState(target, enabled = false)
                    assertNotNull(unknown)
                    assertEquals("unknown", unknown!!.phase)
                    assertFalse(unknown.enabled)
                    assertTrue(unknown.discussEnabled)
                }
            }
        }
    }

    @Test fun buildCodexPlanDecisionActionsGuardsSendingAndDismissesDecisions() = runTest {
        val scope = RuntimeScope("account", "workspace")
        val target = CodexPlanTarget("a-1", "p-1", "turn-1")
        val noSend: suspend (RuntimeScope, SendTextRequest) -> RuntimeResult.Sent = { _, _ ->
            error("sendTurn must not be called")
        }

        // No target: no state and no send.
        val noTargetHolders = ChatDecisionHolders(scope)
        var beforeCalls = 0
        var submittedCalls = 0
        val noTargetActions = buildCodexActions(
            coroutines = this,
            scope = scope,
            holders = noTargetHolders,
            onBeforeSend = { beforeCalls++ },
            sendTurn = noSend,
            onSubmitted = { submittedCalls++ },
        )
        assertNull(noTargetActions.state)
        noTargetActions.onExecute()
        advanceUntilIdle()
        assertEquals(0, beforeCalls)
        assertEquals(0, submittedCalls)

        // Disabled session: state is hidden and execution is refused before sending.
        val disabledHolders = ChatDecisionHolders(scope)
        disabledHolders.codexPlanTarget = target
        val disabledActions = buildCodexActions(
            coroutines = this,
            scope = scope,
            holders = disabledHolders,
            enabled = false,
            onBeforeSend = { beforeCalls++ },
            sendTurn = noSend,
            onSubmitted = { submittedCalls++ },
        )
        assertNull(disabledActions.state)
        disabledActions.onExecute()
        advanceUntilIdle()
        assertEquals(0, beforeCalls)
        assertEquals(0, submittedCalls)

        // Discuss dismisses an available decision.
        val discussHolders = ChatDecisionHolders(scope)
        discussHolders.codexPlanTarget = target
        val discussActions = buildCodexActions(
            coroutines = this,
            scope = scope,
            holders = discussHolders,
            sendTurn = noSend,
        )
        assertNotNull(discussActions.state)
        discussActions.onDiscuss()
        assertEquals("dismissed", discussHolders.codexPlanState.attempt?.phase)
        assertNull(discussHolders.codexPlanState.uiState(target, enabled = true))

        // Discuss also exits an unconfirmed outcome even after the target is gone and sending is disabled.
        val unknownHolders = ChatDecisionHolders(scope)
        unknownHolders.codexPlanState = CodexPlanDecisionState()
            .beginExecute(target, enabled = true, sendId = "send-unknown")!!
            .finishExecute("send-unknown", "unknown")
        unknownHolders.codexPlanTarget = null
        val unknownActions = buildCodexActions(
            coroutines = this,
            scope = scope,
            holders = unknownHolders,
            enabled = false,
            sendTurn = noSend,
        )
        val unknownState = unknownActions.state
        assertNotNull(unknownState)
        assertEquals("unknown", unknownState!!.phase)
        assertFalse(unknownState.enabled)
        assertTrue(unknownState.discussEnabled)
        unknownActions.onDiscuss()
        assertEquals("dismissed", unknownHolders.codexPlanState.attempt?.phase)
        assertNull(unknownHolders.codexPlanState.uiState(target = null, enabled = false))
        advanceUntilIdle()
    }

}
