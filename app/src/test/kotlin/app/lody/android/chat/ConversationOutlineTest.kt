package app.lody.android.chat

import app.lody.android.runtime.MessageQuoteBlock
import app.lody.android.runtime.MessageReference
import app.lody.android.runtime.TurnItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationOutlineTest {
    private val userIdentity = TurnIdentity(name = "You")
    private val agentIdentity = TurnIdentity(name = "Lody")

    private fun userEntry(
        id: String,
        text: String,
        references: List<MessageReference> = emptyList(),
        quotes: List<MessageQuoteBlock> = emptyList(),
    ): ChatEntry.User = ChatEntry.User(
        id = id,
        text = text,
        who = userIdentity,
        references = references,
        quotes = quotes,
    )

    private fun assistantEntry(
        id: String,
        items: List<TurnItem>,
        working: Boolean = false,
    ): ChatEntry.Assistant = ChatEntry.Assistant(
        id = id,
        layout = TurnLayout.build(id, items, finished = !working),
        prose = emptyMap(),
        who = agentIdentity,
        working = working,
    )

    @Test
    fun groupsUserAndAssistantTurnsIntoRoundsAndCountsUserDriven() {
        val builder = ConversationOutlineBuilder()
        val entries = listOf(
            assistantEntry("a0", listOf(TurnItem.Text("t0", "Scheduled start summary"))),
            userEntry("u1", "First question"),
            assistantEntry("a1", listOf(TurnItem.Text("t1", "First **answer** body"))),
            ChatEntry.SettledNotice("sn1", null, null, false),
            userEntry("u2", "Second question"),
            assistantEntry("a2", listOf(TurnItem.Text("t2", "Second answer"))),
            userEntry("u3", "Third question"),
            assistantEntry("a3", listOf(TurnItem.Text("t3", "Third answer"))),
        )

        val outline = builder.build(entries)
        assertEquals(4, outline.size)
        assertTrue(outline[0].startsWithAgent)
        assertEquals("", outline[0].title)
        assertEquals("Scheduled start summary", outline[0].preview)
        assertEquals(1, outline[0].roundNumber)

        assertFalse(outline[1].startsWithAgent)
        assertEquals("First question", outline[1].title)
        assertEquals("First answer body", outline[1].preview)
        assertEquals(2, outline[1].roundNumber)

        // Agent-initiated leading round does not count toward OUTLINE_MIN_USER_ROUNDS (4).
        assertEquals(3, ConversationOutline.countUserDrivenRounds(outline))

        val withFourth = builder.build(entries + userEntry("u4", "Fourth question"))
        assertEquals(5, withFourth.size)
        assertEquals(4, ConversationOutline.countUserDrivenRounds(withFourth))
    }

    @Test
    fun reusesOutlineReferenceWhenStreamingDoesNotChangeSummaryOrWeight() {
        val builder = ConversationOutlineBuilder()
        val u1 = userEntry("u1", "Explain caching")
        val a1 = assistantEntry("a1", listOf(TurnItem.Text("t1", "Done.")))
        val u2 = userEntry("u2", "Streaming question")
        val prefix = "A".repeat(OUTLINE_SUMMARY_SOURCE_WINDOW + 100)
        val a2First = assistantEntry("a2", listOf(TurnItem.Text("t2", prefix)), working = true)
        val a2Second = assistantEntry("a2", listOf(TurnItem.Text("t2", prefix + " extra tail")), working = true)

        val first = builder.build(listOf(u1, a1, u2, a2First))
        val second = builder.build(listOf(u1, a1, u2, a2Second))
        assertSame(first, second)
    }

    @Test
    fun weightTracksProseOnlyAndIgnoresToolPayloads() {
        val builder = ConversationOutlineBuilder()
        val hugeToolOutput = TurnItem.Tool(
            id = "tool-1",
            kind = "bash",
            title = "x".repeat(10_000),
            status = "completed",
            hasDetail = true,
        )
        val outline = builder.build(
            listOf(
                userEntry("u1", "Short"),
                assistantEntry("a1", listOf(hugeToolOutput, TurnItem.Text("t1", "Short reply"))),
                userEntry("u2", "Medium"),
                assistantEntry("a2", listOf(TurnItem.Text("t2", "m".repeat(OUTLINE_WEIGHT_MEDIUM)))),
                userEntry("u3", "Heavy"),
                assistantEntry("a3", listOf(TurnItem.Text("t3", "h".repeat(OUTLINE_WEIGHT_HEAVY)))),
            ),
        )
        assertEquals(0, outline[0].weight)
        assertEquals(2, outline[1].weight)
        assertEquals(3, outline[2].weight)
    }

    @Test
    fun fallsBackToProposedPlanWhenAssistantHasNoTextAndSupportsProseFactory() {
        val builder = ConversationOutlineBuilder()
        val planAssistant = assistantEntry(
            "a1",
            listOf(TurnItem.ProposedPlan("p1", "# Rollout Plan\n\nShip incrementally.")),
        )
        val proseAssistant = ChatEntry.Assistant.prose(
            id = "a2",
            markdown = MarkdownBlocks(listOf("Factory prose reply"), streaming = false),
            who = agentIdentity,
        )
        val outline = builder.build(
            listOf(
                userEntry("u1", "Draft a plan"),
                planAssistant,
                userEntry("u2", "Quick reply"),
                proseAssistant,
            ),
        )
        assertEquals("Rollout Plan Ship incrementally.", outline[0].preview)
        assertEquals("Factory prose reply", outline[1].preview)
    }

    @Test
    fun truncatesByCodePointsWithoutSplittingEmoji() {
        val text = "🚀".repeat(OUTLINE_TITLE_MAX_LENGTH + 5)
        val truncated = ConversationOutline.truncateCodePoints(text, OUTLINE_TITLE_MAX_LENGTH)
        assertTrue(truncated.endsWith("…"))
        val withoutEllipsis = truncated.removeSuffix("…")
        assertEquals(OUTLINE_TITLE_MAX_LENGTH, withoutEllipsis.codePointCount(0, withoutEllipsis.length))
        assertFalse(withoutEllipsis.any { Character.isHighSurrogate(it) && withoutEllipsis.last() == it })
    }

    @Test
    fun resolvesActiveOutlineIndexInBottomAnchoredReverseLayout() {
        // Chronological order: round 0 is oldest (highest row index), round 3 is newest (lowest row index).
        val anchors = listOf(
            ConversationOutlineAnchor(outlineIndex = 0, rowIndex = 30),
            ConversationOutlineAnchor(outlineIndex = 1, rowIndex = 20),
            ConversationOutlineAnchor(outlineIndex = 2, rowIndex = 10),
            ConversationOutlineAnchor(outlineIndex = 3, rowIndex = 2),
        )
        val visibleHeight = 1000

        // At bottom forces newest round even when round 2's top sits above viewport top.
        val bottomVisible = listOf(
            OutlineVisibleRow(index = 0, offsetPx = 0, sizePx = 10),
            OutlineVisibleRow(index = 2, offsetPx = 200, sizePx = 120),
            OutlineVisibleRow(index = 10, offsetPx = 900, sizePx = 150),
        )
        assertEquals(3, ConversationOutline.resolveActiveIndex(anchors, bottomVisible, visibleHeight, isAtBottom = true))

        // Mid-scroll: round 1 (index 20) is above viewport (20 > 12), round 2 (index 10) has top 620 (< 976).
        val midVisible = listOf(
            OutlineVisibleRow(index = 8, offsetPx = 100, sizePx = 200),
            OutlineVisibleRow(index = 10, offsetPx = 500, sizePx = 120),
            OutlineVisibleRow(index = 12, offsetPx = 800, sizePx = 220),
        )
        assertEquals(1, ConversationOutline.resolveActiveIndex(anchors, midVisible, visibleHeight, isAtBottom = false))

        // Round 2 just reached top edge within tolerance (top = 980 >= 1000 - 24).
        val edgeVisible = listOf(
            OutlineVisibleRow(index = 10, offsetPx = 860, sizePx = 120),
            OutlineVisibleRow(index = 12, offsetPx = 990, sizePx = 120),
        )
        assertEquals(2, ConversationOutline.resolveActiveIndex(anchors, edgeVisible, visibleHeight, isAtBottom = false))

        // Scrolled above round 0 clamps to round 0.
        val aboveFirst = listOf(
            OutlineVisibleRow(index = 30, offsetPx = 400, sizePx = 100),
            OutlineVisibleRow(index = 31, offsetPx = 900, sizePx = 100),
        )
        assertEquals(0, ConversationOutline.resolveActiveIndex(anchors, aboveFirst, visibleHeight, isAtBottom = false))
    }

    @Test
    fun geometryBellMagnificationIsMonotonicAndLandmarksPreserveEndpoints() {
        val lightest = ConversationOutlineGeometry.restingWidthDp(0)
        val heaviest = ConversationOutlineGeometry.restingWidthDp(3)
        val peak = ConversationOutlineGeometry.tickWidthDp(lightest, 0f)
        val near = ConversationOutlineGeometry.tickWidthDp(heaviest, 1f)
        val far = ConversationOutlineGeometry.tickWidthDp(heaviest, (ConversationOutlineGeometry.BELL_RADIUS + 1).toFloat())
        assertEquals(ConversationOutlineGeometry.BELL_PEAK_WIDTH_DP, peak, 0.01f)
        assertTrue(peak > near)
        assertEquals(heaviest, far, 0.01f)

        val landmarks = ConversationOutlineGeometry.landmarks(totalCount = 50, maxTicks = 10)
        assertEquals(10, landmarks.size)
        assertEquals(0, landmarks.first())
        assertEquals(49, landmarks.last())
        assertEquals(landmarks.sorted(), landmarks)

        assertEquals(0, ConversationOutlineGeometry.scrubRoundIndex(0f, 10f, 220f, 20))
        assertEquals(19, ConversationOutlineGeometry.scrubRoundIndex(220f, 10f, 220f, 20))
        assertEquals(10, ConversationOutlineGeometry.scrubRoundIndex(115f, 10f, 220f, 20))
    }

    @Test
    fun visibilityStateMachineClearsOnUnavailableAndLingersAfterScroll() {
        var state = ConversationOutlineVisibility()
        state = state.update(available = true, scrolling = true)
        assertTrue(state.shown)
        assertFalse(state.lingering)

        state = state.update(available = true, scrolling = false)
        assertTrue(state.shown)
        assertTrue(state.lingering)

        state = state.hide()
        assertFalse(state.shown)

        state = state.update(available = true, touching = true)
        assertTrue(state.shown)
        assertFalse(state.lingering)
        assertTrue(state.hide().shown)

        state = state.update(available = false)
        assertFalse(state.shown)
        assertFalse(state.touching)
    }

    @Test
    fun foldableWidePaneKeepsRailPersistentUntilFoldedBackToCompact() {
        assertFalse(ConversationOutlineGeometry.shouldKeepRailPersistent(360f, isRegularLayout = false))
        assertFalse(ConversationOutlineGeometry.shouldKeepRailPersistent(640f, isRegularLayout = false))
        assertFalse(ConversationOutlineGeometry.shouldKeepRailPersistent(480f, isRegularLayout = true))
        assertTrue(ConversationOutlineGeometry.shouldKeepRailPersistent(520f, isRegularLayout = true))

        var state = ConversationOutlineVisibility()
        state = state.update(available = true, scrolling = false, persistent = true)
        assertTrue(state.shown)
        assertFalse(state.lingering)
        assertTrue(state.hide().shown)

        // Folding back to Compact drops persistence and lets the rail linger and fade out.
        state = state.update(available = true, scrolling = false, persistent = false)
        assertTrue(state.shown)
        assertTrue(state.lingering)
        assertFalse(state.hide().shown)
    }
}
