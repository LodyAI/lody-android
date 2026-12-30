package app.lody.android.chat

import app.lody.android.runtime.BotActionItem
import app.lody.android.runtime.BotActionResolution
import app.lody.android.runtime.BotProactiveCard
import app.lody.android.runtime.BotReplyRef
import app.lody.android.runtime.OperationCard
import app.lody.android.runtime.OperationEvent
import app.lody.android.runtime.RuntimeEvent
import app.lody.android.runtime.RuntimeProtocol
import app.lody.android.runtime.SessionMessage
import app.lody.android.runtime.SystemNotice
import app.lody.android.runtime.SystemNoticeEvents
import app.lody.android.runtime.TurnItem
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BotStreamModelTest {
    private fun msg(
        id: String,
        role: String,
        text: String,
        streaming: Boolean = false,
        authorKind: String? = null,
        timestamp: String? = null,
        items: List<TurnItem> = emptyList(),
        operations: List<OperationEvent> = emptyList(),
    ) = SessionMessage(
        id = id,
        role = role,
        text = text,
        streaming = streaming,
        authorKind = authorKind,
        timestamp = timestamp,
        items = items,
        operations = operations,
    )

    @Test fun hidesSyntheticAndNonHumanUserTurns() {
        assertTrue(BotStreamModel.isHiddenBotUserTurn(msg("1", "user", "hi", authorKind = "agent")))
        assertTrue(BotStreamModel.isHiddenBotUserTurn(msg("2", "user", "hi", authorKind = "external")))
        assertTrue(BotStreamModel.isHiddenBotUserTurn(msg("3", "user", "hi", authorKind = "system")))
        assertTrue(BotStreamModel.isHiddenBotUserTurn(msg("4", "user", "<bot_watchdog_wake>ping</bot_watchdog_wake>")))
        assertTrue(BotStreamModel.isHiddenBotUserTurn(msg("5", "user", "  <bot_collab_result_wake>done</bot_collab_result_wake>")))
        assertFalse(BotStreamModel.isHiddenBotUserTurn(msg("6", "user", "Check CI", authorKind = "human")))
        assertFalse(BotStreamModel.isHiddenBotUserTurn(msg("7", "user", "Check CI")))
    }

    @Test fun projectsBotBubblesCardsReactionsDispatchAndHidesInternalItems() {
        val messages = listOf(
            msg("u1", "user", "Run release checks", authorKind = "human", timestamp = "2026-06-01T10:00:00Z"),
            msg(
                id = "sys-progress",
                role = "system",
                text = "",
                operations = listOf(
                    OperationEvent(
                        id = "op-1",
                        creates = true,
                        cards = listOf(OperationCard("child-1", "CI Run", "running", null)),
                        isCompletion = false,
                    ),
                ),
            ),
            msg(
                id = "sys-completion",
                role = "system",
                text = "",
                operations = listOf(
                    OperationEvent(
                        id = "op-2",
                        creates = true,
                        cards = listOf(OperationCard("child-1", "CI Run", "succeeded", null)),
                        isCompletion = true,
                    ),
                ),
            ),
            msg("u-wake", "user", "<bot_watchdog_wake>poll</bot_watchdog_wake>", authorKind = "system"),
            msg(
                id = "a1",
                role = "assistant",
                text = "Internal scratchpad",
                streaming = false,
                items = listOf(
                    TurnItem.Thought("th1", "Thinking internally"),
                    TurnItem.Tool("tl1", "exec", "Bash", "completed"),
                    TurnItem.Text("tx1", "Internal prose that must stay hidden"),
                    TurnItem.BotMessage(
                        id = "bm1",
                        messageId = "msg-1",
                        body = "Checks passed.",
                        replyTo = BotReplyRef(
                            targetKind = "user_turn",
                            turnId = "u1",
                            threadRootId = "u1",
                            author = "user",
                            previewText = "",
                        ),
                        linkedSessionIds = listOf("child-1"),
                    ),
                    TurnItem.BotMessage(
                        id = "bm2",
                        messageId = "msg-2",
                        body = "Ready when you are.",
                        card = BotProactiveCard(
                            kind = "decision",
                            title = "Ship v1.2?",
                            actions = listOf(
                                BotActionItem(
                                    id = "ship",
                                    label = "Ship now",
                                    tone = "primary",
                                    intentKind = "bot_prompt",
                                    prompt = "Ship v1.2",
                                ),
                            ),
                        ),
                    ),
                ),
            ),
            msg("u2", "user", "Thanks!", authorKind = "human"),
            msg(
                id = "a2",
                role = "assistant",
                text = "",
                streaming = true,
                items = listOf(
                    TurnItem.BotReaction("rx1", "🎉", targetTurnId = "u2"),
                    TurnItem.BotStatus("st1", "Summarizing release notes…"),
                ),
            ),
        )

        val entries = BotStreamModel.projectEntries(
            transcriptMessages = messages,
            botContext = ChatBotContext("bot:1", "Release Bot"),
            formatTime = { "10:00" },
            parseMarkdown = { _, text -> MarkdownBlocks(listOf(text), streaming = false) },
        )

        assertEquals(6, entries.size)

        val u1 = entries[0] as ChatEntry.User
        assertEquals("u1", u1.id)
        assertEquals("\uD83E\uDEE1", u1.reactionEmoji)

        val ops = entries[1] as ChatEntry.Operations
        assertEquals("sys-progress", ops.id)
        assertEquals(1, ops.events.size)

        val b1 = entries[2] as ChatEntry.BotBubble
        assertEquals("Checks passed.", b1.body)
        assertTrue(b1.showAvatar)
        assertEquals("Run release checks", b1.replyPreview)

        val b2 = entries[3] as ChatEntry.BotBubble
        assertEquals("Ready when you are.", b2.body)
        assertFalse(b2.showAvatar)

        val card = entries[4] as ChatEntry.BotCard
        assertEquals("Ship v1.2?", card.card.title)

        val u2 = entries[5] as ChatEntry.User
        assertEquals("u2", u2.id)
        assertEquals("🎉", u2.reactionEmoji)

        assertEquals("Summarizing release notes…", BotStreamModel.resolveLiveStatus(messages))
        assertNull(BotStreamModel.resolveLiveStatus(messages.dropLast(1)))
    }

    @Test fun parsesBotNoticeEventsAndRuntimeProtocolBotItems() {
        val collabJson = JSONObject(
            """
            {
              "itemId": "n1",
              "type": "system_notice",
              "name": "bot_collab_request",
              "meta": {
                "requestId": "req-9",
                "fromUserName": "Alice",
                "toBotName": "Ops Bot",
                "direction": "outgoing",
                "prompt": "Review rollout",
                "status": "draft_ready"
              }
            }
            """.trimIndent(),
        )
        val collab = SystemNoticeEvents.parse(collabJson) as SystemNotice.BotCollabRequest
        assertEquals("req-9", collab.requestId)
        assertEquals("running", collab.status)
        assertEquals("Ops Bot", collab.toBotName)

        val triggerJson = JSONObject(
            """
            {
              "itemId": "n2",
              "type": "system_notice",
              "name": "bot_trigger_receipt",
              "meta": {
                "receiptId": "rc-1",
                "pluginId": "github",
                "triggerTitle": "PR #42 opened",
                "outcome": "completed",
                "summary": "Opened by Alice",
                "contextSessionId": "s-ctx"
              }
            }
            """.trimIndent(),
        )
        val trigger = SystemNoticeEvents.parse(triggerJson) as SystemNotice.BotTriggerReceipt
        assertEquals("rc-1", trigger.receiptId)
        assertEquals("PR #42 opened", trigger.triggerTitle)
        assertEquals("s-ctx", trigger.contextSessionId)

        val envelopeJson = JSONObject(
            """
            {
              "v": 1,
              "status": "live",
              "entries": [
                {
                  "id": "m1",
                  "role": "user",
                  "status": "seen",
                  "finished": true,
                  "authorKind": "human",
                  "items": [{ "itemId": "t1", "type": "text", "text": "Hi" }]
                },
                {
                  "id": "m2",
                  "role": "assistant",
                  "status": "running",
                  "finished": false,
                  "items": [
                    { "itemId": "rx", "type": "bot_reaction", "emoji": "👍", "targetTurnId": "m1" },
                    { "itemId": "st", "type": "bot_status", "status": "Checking…" },
                    {
                      "itemId": "bm",
                      "id": "msg-bm",
                      "type": "bot_message",
                      "body": "Hello!",
                      "linkedSessionIds": ["s-child"],
                      "card": {
                        "kind": "decision",
                        "title": "Summary",
                        "actions": [{
                          "id": "a1",
                          "label": "Continue",
                          "tone": "primary",
                          "intentKind": "bot_prompt",
                          "prompt": "go"
                        }]
                      },
                      "actionResolutions": {
                        "a1": { "status": "executed", "resolvedAt": 1700000000000 }
                      }
                    }
                  ]
                }
              ]
            }
            """.trimIndent(),
        )
        val wireEvent = JSONObject()
            .put("type", "session")
            .put("sessionId", "s-bot")
            .put("session", envelopeJson.toString())
        val sessionEvent = RuntimeProtocol.event(wireEvent) as RuntimeEvent.SessionUpdated
        assertEquals("human", sessionEvent.snapshot.messages[0].authorKind)
        val items = sessionEvent.snapshot.messages[1].items
        assertEquals(3, items.size)
        assertEquals("👍", (items[0] as TurnItem.BotReaction).emoji)
        assertEquals("m1", (items[0] as TurnItem.BotReaction).targetTurnId)
        assertEquals("Checking…", (items[1] as TurnItem.BotStatus).status)
        val bm = items[2] as TurnItem.BotMessage
        assertEquals("Hello!", bm.body)
        assertEquals(listOf("s-child"), bm.linkedSessionIds)
        assertEquals("Summary", bm.card?.title)
        assertEquals("bot_prompt", bm.card?.actions?.single()?.intentKind)
        assertEquals("executed", bm.actionResolutions["a1"]?.status)
    }

    @Test fun resolveCardStateDetectsChosenRepliedAndDismissedCards() {
        val card = BotProactiveCard(
            kind = "decision",
            title = "Notify on new PR",
            actions = listOf(
                BotActionItem("notify", "Enable trigger (notify-only)", tone = "primary", intentKind = "client_command"),
                BotActionItem("delegate", "Enable with auto-delegation", tone = "default", intentKind = "client_command"),
            ),
        )

        val unresolved = BotStreamModel.resolveCardState(card, emptyMap())
        assertFalse(unresolved.isResolved)
        assertNull(unresolved.chosenAction)

        val chosen = BotStreamModel.resolveCardState(
            card,
            mapOf("notify" to BotActionResolution("executed", resolvedAt = 1_700_000_000L)),
        )
        assertTrue(chosen.isResolved)
        assertEquals("notify", chosen.chosenAction?.id)
        assertFalse(chosen.isDismissed)

        val replied = BotStreamModel.resolveCardState(
            card,
            mapOf(
                BotStreamModel.BOT_CUSTOM_FEEDBACK_ACTION_ID to
                    BotActionResolution("executed", resolvedAt = 1_700_000_000L, summary = "Only notify drafts"),
            ),
        )
        assertTrue(replied.isResolved)
        assertEquals("Only notify drafts", replied.customFeedbackSummary)
        assertFalse(replied.isDismissed)

        val cardDismissed = BotStreamModel.resolveCardState(
            card,
            mapOf(BotStreamModel.BOT_CARD_DISMISSED_ACTION_ID to BotActionResolution("dismissed")),
        )
        assertTrue(cardDismissed.isResolved)
        assertTrue(cardDismissed.isDismissed)

        val allActionsDismissed = BotStreamModel.resolveCardState(
            card,
            mapOf(
                "notify" to BotActionResolution("dismissed"),
                "delegate" to BotActionResolution("dismissed"),
            ),
        )
        assertTrue(allActionsDismissed.isResolved)
        assertTrue(allActionsDismissed.isDismissed)
    }
}
