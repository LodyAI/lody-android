package app.lody.android.chat

import app.lody.android.runtime.BotActionItem
import app.lody.android.runtime.BotActionResolution
import app.lody.android.runtime.BotProactiveCard
import app.lody.android.runtime.SessionMessage
import app.lody.android.runtime.SystemNotice
import app.lody.android.runtime.TurnItem
import java.time.Instant

/** Resolved choice/dismissal state of a [BotProactiveCard], mirroring Desktop `resolveBotProactiveCard`. */
data class BotCardResolutionState(
    val chosenAction: BotActionItem? = null,
    val chosenResolution: BotActionResolution? = null,
    val customFeedbackSummary: String? = null,
    val isDismissed: Boolean = false,
) {
    val isResolved: Boolean
        get() = chosenAction != null || chosenResolution != null || customFeedbackSummary != null || isDismissed
}

/** Resolved Bot metadata carried by [ChatContext] when viewing a Bot or Bot-hosted conversation. */
data class ChatBotContext(
    val botId: String?,
    val name: String,
    val description: String? = null,
    val avatarDataUrl: String? = null,
    val isPrimary: Boolean = false,
    val isShared: Boolean = false,
    val isOwner: Boolean = true,
    val ownerName: String? = null,
    /** Safe navigable Bot chat session id (used by Host Bot crumb to jump back to the Bot). */
    val sessionId: String? = null,
)

/**
 * Pure projection of a Bot session's [SessionMessage] history into clean user-facing chat entries,
 * mirroring Desktop `packages/components/src/components/bot/bot-stream-model.ts`.
 *
 * Key rules:
 * - Hide synthetic/non-human user turns (`authorKind` in `agent`/`external`/`system`, or
 *   `<bot_watchdog_wake>` / `<bot_collab_result_wake>` envelopes).
 * - Hide internal assistant `text`, `thought`, `tool`, `task`, and `compaction` items; surface only
 *   explicit `bot_message` bubbles/cards, `bot_collab_request` & `bot_trigger_receipt` notices,
 *   proposals, and failure notices.
 * - Hide `operation_completion` / `operation_completion_batch` system entries while preserving
 *   `operation_progress` dispatched session cards.
 * - Attach explicit `bot_reaction` emojis (or implicit `"🫡"` when a dispatch follows a user turn)
 *   to the corresponding human user turn.
 */
object BotStreamModel {
    private val HIDDEN_AUTHOR_KINDS = setOf("agent", "external", "system")
    private const val WATCHDOG_WAKE_OPEN = "<bot_watchdog_wake>"
    private const val COLLAB_RESULT_WAKE_OPEN = "<bot_collab_result_wake>"
    private const val DISPATCH_IMPLICIT_REACTION = "\uD83E\uDEE1" // 🫡
    private const val REPLY_PREVIEW_MAX_CHARS = 120
    const val BOT_CARD_DISMISSED_ACTION_ID = "__card_dismissed__"
    const val BOT_CUSTOM_FEEDBACK_ACTION_ID = "__custom_feedback__"

    /**
     * Derives whether a proactive card has already been chosen, custom-replied, or dismissed from
     * its persisted [resolutions], matching Desktop `bot-action-engine.ts`.
     */
    fun resolveCardState(
        card: BotProactiveCard,
        resolutions: Map<String, BotActionResolution>,
    ): BotCardResolutionState {
        if (resolutions.isEmpty()) return BotCardResolutionState()
        val chosenPair = card.actions.firstNotNullOfOrNull { action ->
            resolutions[action.id]?.takeIf { it.status == "executed" }?.let { action to it }
        }
        val fallbackExecuted = if (chosenPair == null) {
            resolutions.entries.firstOrNull { (key, value) ->
                key != BOT_CUSTOM_FEEDBACK_ACTION_ID && value.status == "executed"
            }?.value
        } else {
            null
        }
        val customFeedback = resolutions[BOT_CUSTOM_FEEDBACK_ACTION_ID]
            ?.takeIf { it.status == "executed" }
            ?.summary
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val isDismissed = chosenPair == null && fallbackExecuted == null && customFeedback == null && (
            resolutions[BOT_CARD_DISMISSED_ACTION_ID]?.status == "dismissed" ||
                (card.actions.isNotEmpty() && card.actions.all { resolutions[it.id]?.status == "dismissed" })
            )
        return BotCardResolutionState(
            chosenAction = chosenPair?.first,
            chosenResolution = chosenPair?.second ?: fallbackExecuted,
            customFeedbackSummary = customFeedback,
            isDismissed = isDismissed,
        )
    }

    /** True when a user turn in a Bot session is a synthetic wake or non-human message that must stay hidden. */
    fun isHiddenBotUserTurn(message: SessionMessage): Boolean {
        if (message.role != "user") return false
        val kind = message.authorKind?.trim()?.lowercase()
        if (kind != null && kind in HIDDEN_AUTHOR_KINDS) return true
        val trimmed = message.text.trimStart()
        return trimmed.startsWith(WATCHDOG_WAKE_OPEN) || trimmed.startsWith(COLLAB_RESULT_WAKE_OPEN)
    }

    /**
     * Maps human user turn IDs to the emoji reaction shown beneath their bubble.
     * Explicit `bot_reaction` items always overwrite the implicit `"🫡"` dispatch reaction.
     */
    fun buildUserReactions(messages: List<SessionMessage>): Map<String, String> {
        val reactions = LinkedHashMap<String, String>()
        var lastVisibleUserId: String? = null
        for (message in messages) {
            when (message.role) {
                "user" -> {
                    if (message.status != "queued" && !isHiddenBotUserTurn(message)) {
                        lastVisibleUserId = message.id
                    }
                }
                "system" -> {
                    val hasVisibleDispatch = message.operations.any { !it.isCompletion && it.cards.isNotEmpty() }
                    val target = lastVisibleUserId
                    if (hasVisibleDispatch && target != null && target !in reactions) {
                        reactions[target] = DISPATCH_IMPLICIT_REACTION
                    }
                }
                "assistant" -> {
                    for (item in message.items) {
                        if (item is TurnItem.BotReaction && item.emoji.isNotBlank()) {
                            val target = item.targetTurnId?.takeIf { it.isNotBlank() } ?: lastVisibleUserId
                            if (target != null) {
                                reactions[target] = item.emoji
                            }
                        }
                    }
                }
            }
        }
        return reactions
    }

    /**
     * Returns the latest live `bot_status` label from an unfinished assistant turn, or `null` when
     * no Bot turn is currently streaming or no status has been emitted.
     */
    fun resolveLiveStatus(messages: List<SessionMessage>): String? {
        val lastAssistant = messages.lastOrNull { it.role == "assistant" } ?: return null
        if (!lastAssistant.streaming) return null
        return lastAssistant.items
            .asReversed()
            .filterIsInstance<TurnItem.BotStatus>()
            .firstNotNullOfOrNull { it.status.trim().takeIf(String::isNotEmpty) }
    }

    /** Builds compact single-line reply preview snippets keyed by user turn ID and `bot_message` ID. */
    fun buildReplyPreviews(messages: List<SessionMessage>): Map<String, String> {
        val previews = HashMap<String, String>()
        for (message in messages) {
            when (message.role) {
                "user" -> {
                    if (message.status != "queued" && !isHiddenBotUserTurn(message)) {
                        compactSnippet(message.text)?.let { previews[message.id] = it }
                    }
                }
                "assistant" -> {
                    for (item in message.items) {
                        if (item is TurnItem.BotMessage) {
                            val snippet = compactSnippet(item.body) ?: compactSnippet(item.card?.title.orEmpty())
                            if (snippet != null) {
                                previews[item.messageId] = snippet
                                previews[item.id] = snippet
                                previews["${message.id}:${item.id}"] = snippet
                            }
                        }
                    }
                }
            }
        }
        return previews
    }

    /**
     * Projects [transcriptMessages] (with queued user messages already excluded) into ordered
     * [ChatEntry] items for a Bot conversation.
     */
    internal inline fun projectEntries(
        transcriptMessages: List<SessionMessage>,
        botContext: ChatBotContext?,
        formatTime: (String?) -> String,
        parseMarkdown: (cacheKey: String, text: String) -> MarkdownBlocks,
    ): List<ChatEntry> {
        val reactions = buildUserReactions(transcriptMessages)
        val replyPreviews = buildReplyPreviews(transcriptMessages)
        val out = ArrayList<ChatEntry>(transcriptMessages.size)
        val botName = botContext?.name.orEmpty()
        val botAvatar = botContext?.avatarDataUrl
        var previousWasBotBubble = false

        for (message in transcriptMessages) {
            when (message.role) {
                "user" -> {
                    if (isHiddenBotUserTurn(message)) continue
                    previousWasBotBubble = false
                    out += ChatEntry.User(
                        id = message.id,
                        text = message.text,
                        who = TurnIdentity(
                            name = message.author?.displayName.orEmpty(),
                            time = formatTime(message.timestamp),
                            agent = message.author,
                        ),
                        delivery = delivery(message.status, delivered = message.delivered),
                        attachments = message.attachments,
                        references = message.references,
                        quotes = message.quotes,
                        guideDelivery = message.guideDelivery,
                        reactionEmoji = reactions[message.id],
                    )
                }
                "system" -> {
                    val visibleOps = message.operations.filterNot { it.isCompletion }
                    val visibleNotices = message.notices.filter { it !is SystemNotice.Settled }
                    if (visibleOps.isNotEmpty() || message.proposals.isNotEmpty() || visibleNotices.isNotEmpty()) {
                        previousWasBotBubble = false
                        out += ChatEntry.Operations(
                            id = message.id,
                            events = visibleOps,
                            proposals = message.proposals,
                            notices = visibleNotices,
                        )
                    }
                }
                "assistant" -> {
                    for (item in message.items) {
                        when (item) {
                            is TurnItem.BotMessage -> {
                                val hasBubble = item.hasBubbleBody || item.linkedSessionIds.isNotEmpty()
                                val isoStamp = item.createdAt?.let { runCatching { Instant.ofEpochMilli(it).toString() }.getOrNull() }
                                    ?: message.timestamp
                                val itemTime = formatTime(isoStamp)
                                if (hasBubble) {
                                    val entryId = "${message.id}:${item.id}"
                                    val markdown = if (item.body.isNotBlank()) {
                                        parseMarkdown(entryId, item.body)
                                    } else {
                                        MarkdownBlocks(emptyList(), streaming = false)
                                    }
                                    val preview = item.replyTo?.previewText?.trim()?.takeIf { it.isNotEmpty() }
                                        ?: item.replyTo?.bubbleId?.let(replyPreviews::get)
                                        ?: item.replyTo?.turnId?.let(replyPreviews::get)
                                    out += ChatEntry.BotBubble(
                                        id = entryId,
                                        messageId = item.messageId,
                                        body = item.body,
                                        markdown = markdown,
                                        images = item.images,
                                        files = item.files,
                                        replyTo = item.replyTo,
                                        replyPreview = preview,
                                        linkedSessionIds = item.linkedSessionIds,
                                        time = itemTime,
                                        showAvatar = !previousWasBotBubble,
                                        botName = botName,
                                        botAvatarDataUrl = botAvatar,
                                    )
                                    previousWasBotBubble = true
                                }
                                item.card?.let { card ->
                                    previousWasBotBubble = false
                                    out += ChatEntry.BotCard(
                                        id = "${message.id}:${item.id}:card",
                                        messageId = item.messageId,
                                        card = card,
                                        resolutions = item.actionResolutions,
                                        time = itemTime,
                                    )
                                }
                            }
                            is TurnItem.BotNotice -> {
                                previousWasBotBubble = false
                                out += ChatEntry.BotNotice(
                                    id = "${message.id}:${item.id}",
                                    notice = item.notice,
                                )
                            }
                            is TurnItem.Proposal -> {
                                previousWasBotBubble = false
                                out += ChatEntry.Operations(
                                    id = "${message.id}:${item.id}",
                                    events = emptyList(),
                                    proposals = listOf(item.proposal),
                                )
                            }
                            is TurnItem.Notice -> {
                                if (item.failure && item.text.isNotBlank()) {
                                    previousWasBotBubble = false
                                    out += ChatEntry.Operations(
                                        id = "${message.id}:${item.id}",
                                        events = emptyList(),
                                        notices = listOf(
                                            SystemNotice.Failure(
                                                itemId = item.id,
                                                reason = null,
                                                code = null,
                                                message = item.text,
                                            ),
                                        ),
                                    )
                                }
                            }
                            // Internal assistant reasoning, tool calls, raw prose, reactions and status
                            // are deliberately omitted from the user-facing Bot conversation stream.
                            is TurnItem.Text,
                            is TurnItem.Thought,
                            is TurnItem.Tool,
                            is TurnItem.Task,
                            is TurnItem.ProposedPlan,
                            is TurnItem.Checklist,
                            is TurnItem.Compaction,
                            is TurnItem.Images,
                            is TurnItem.File,
                            is TurnItem.BotReaction,
                            is TurnItem.BotStatus -> Unit
                        }
                    }
                }
            }
        }
        return out
    }

    private fun compactSnippet(raw: String): String? {
        val cleaned = raw.trim().replace(Regex("\\s+"), " ")
        if (cleaned.isEmpty()) return null
        return if (cleaned.length <= REPLY_PREVIEW_MAX_CHARS) cleaned
        else cleaned.take(REPLY_PREVIEW_MAX_CHARS - 1).trimEnd() + "\u2026"
    }
}
