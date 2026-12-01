package app.lody.android.chat

import app.lody.android.runtime.MessageAuthor
import app.lody.android.runtime.MessageAuthorModel
import app.lody.android.runtime.MessageAuthorRole
import app.lody.android.runtime.RuntimeEvent
import app.lody.android.runtime.RuntimeProtocol
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageAuthorTest {

    @Test
    fun decodesDelegatedAgentAndRoleAuthorsWithoutMistakingHumanTurns() {
        val sessionEnvelope = JSONObject()
            .put("v", 1)
            .put("status", "live")
            .put("revision", 1)
            .put(
                "entries",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("id", "delegated-role")
                            .put("role", "user")
                            .put("status", "seen")
                            .put("finished", true)
                            .put("userId", "user-tomahawkd")
                            .put(
                                "author",
                                JSONObject()
                                    .put("kind", "agent")
                                    .put("sessionId", "source-session")
                                    .put("turnId", "source-turn-1")
                                    .put("cliType", "builtin")
                                    .put("agentType", "claude")
                                    .put("brandId", "deepseek")
                                    .put("name", "Claude Code")
                                    .put(
                                        "role",
                                        JSONObject()
                                            .put("id", "planner")
                                            .put("revision", 2)
                                            .put("name", "G3 阶段二 planner")
                                            .put("emoji", ""),
                                    )
                                    .put(
                                        "model",
                                        JSONObject()
                                            .put("id", "claude-opus-4-6")
                                            .put("displayName", "Claude Opus 4.6")
                                            .put("source", "runtime"),
                                    )
                                    .put("reasoningEffort", "high")
                                    .put("fastMode", true)
                                    .put("planMode", false),
                            )
                            .put(
                                "items",
                                JSONArray().put(
                                    JSONObject()
                                        .put("itemId", "t1")
                                        .put("type", "text")
                                        .put("text", "Stage 2 report"),
                                ),
                            ),
                    )
                    .put(
                        JSONObject()
                            .put("id", "human-turn")
                            .put("role", "user")
                            .put("status", "seen")
                            .put("finished", true)
                            .put("userId", "user-tomahawkd")
                            .put(
                                "items",
                                JSONArray().put(
                                    JSONObject()
                                        .put("itemId", "t2")
                                        .put("type", "text")
                                        .put("text", "Approved"),
                                ),
                            ),
                    ),
            )
        val event = RuntimeProtocol.event(
            JSONObject()
                .put("type", "session")
                .put("sessionId", "target-session")
                .put("synced", true)
                .put("session", sessionEnvelope.toString()),
        ) as? RuntimeEvent.SessionUpdated
        assertNotNull(event)
        val messages = event!!.snapshot.messages
        assertEquals(2, messages.size)

        val delegated = messages[0]
        assertEquals("user-tomahawkd", delegated.userId)
        val author = delegated.author
        assertNotNull(author)
        assertEquals("G3 阶段二 planner", author!!.displayName)
        assertEquals("Claude Code", author.name)
        assertEquals("source-session", author.sessionId)
        assertEquals("\uD83E\uDEBC", author.resolvedEmoji)
        assertEquals("Claude Opus 4.6", author.model?.displayName)
        assertEquals("runtime", author.model?.source)
        assertEquals("high", author.reasoningEffort)
        assertEquals(true, author.fastMode)
        assertEquals(false, author.planMode)

        val human = messages[1]
        assertEquals("user-tomahawkd", human.userId)
        assertNull(human.author)
    }

    @Test
    fun resolvesVisualPriorityRoleEmojiBrandProviderTerminalAndInitialFallback() {
        val roleAuthor = MessageAuthor(
            sessionId = "s",
            turnId = "t",
            cliType = "builtin",
            agentType = "codex",
            name = "Codex",
            role = MessageAuthorRole(id = "r1", revision = 1, name = "Reviewer", emoji = "🔎"),
        )
        assertEquals(AgentAuthorVisual.Emoji("🔎"), resolveAgentAuthorVisual(roleAuthor))

        val defaultEmojiRole = roleAuthor.copy(
            role = MessageAuthorRole(id = "r1", revision = 1, name = "Reviewer", emoji = ""),
        )
        assertEquals(AgentAuthorVisual.Emoji("\uD83E\uDEBC"), resolveAgentAuthorVisual(defaultEmojiRole))

        val brandAuthor = MessageAuthor(
            sessionId = "s",
            turnId = "t",
            cliType = "builtin",
            agentType = "claude",
            brandId = "deepseek",
            name = "DeepSeek Claude",
        )
        assertEquals(AgentAuthorVisual.Logo("deepseek"), resolveAgentAuthorVisual(brandAuthor))

        val providerAuthor = MessageAuthor(
            sessionId = "s",
            turnId = "t",
            cliType = "builtin",
            agentType = "antigravity",
            name = "Antigravity",
        )
        assertEquals(AgentAuthorVisual.Logo("antigravity-acp"), resolveAgentAuthorVisual(providerAuthor))

        val customAuthor = MessageAuthor(
            sessionId = "s",
            turnId = "t",
            cliType = "custom",
            agentType = "custom-uuid",
            name = "Custom Runner",
        )
        assertEquals(AgentAuthorVisual.Terminal, resolveAgentAuthorVisual(customAuthor))

        // Missing provider metadata uses Agent name initial instead of guessing from model ID.
        val missingProvider = MessageAuthor(
            sessionId = "s",
            turnId = "t",
            name = "Planner Agent",
            model = MessageAuthorModel(
                id = "claude-opus-4-6",
                displayName = "claude-opus-4-6",
                source = "configured",
            ),
        )
        val fallback = resolveAgentAuthorVisual(missingProvider)
        assertTrue(fallback is AgentAuthorVisual.Initial && fallback.letter == "P")
    }
}
