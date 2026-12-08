package app.lody.android.chat

import app.lody.android.R
import app.lody.android.runtime.PermissionOption
import app.lody.android.runtime.SessionMessage
import app.lody.android.runtime.ToolPermission
import app.lody.android.runtime.TurnItem
import androidx.compose.ui.input.pointer.PointerId
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TranscriptEngineTest {

    @Before
    fun clearCaches() {
        ChatMarkdownStore.clearForTests()
    }

    @Test
    fun onlyTheLastAgentEntryDecidesTheRunningTurn() {
        val user = SessionMessage("u1", "user", "hello", false)
        val open = SessionMessage("a1", "assistant", "", true)
        val system = SessionMessage("s1", "system", "interrupted", false)
        // A system notice between the user and the live agent never hides its turn.
        assertEquals(true to "a1", assistantTurnFacts(listOf(user, open, system)))
        // A later finished reply clears the stale turn instead of steering it.
        val finished = SessionMessage("a2", "assistant", "done", false)
        assertEquals(false to null, assistantTurnFacts(listOf(user, open, system, finished)))
        // A new live reply owns stop and steer again.
        val reopened = SessionMessage("a3", "assistant", "", true)
        assertEquals(true to "a3", assistantTurnFacts(listOf(user, open, finished, reopened)))
    }

    @Test
    fun guideDeliveryStatusMapsProjectedAndOptimisticStates() {
        assertEquals(GuideDeliveryStatus(R.string.chat_guide_confirming, attention = false), guideDeliveryStatus("confirming"))
        assertEquals(GuideDeliveryStatus(R.string.chat_guide_waiting, attention = false), guideDeliveryStatus("waiting"))
        assertEquals(GuideDeliveryStatus(R.string.chat_guide_rejected, attention = true), guideDeliveryStatus("rejected"))
        assertEquals(GuideDeliveryStatus(R.string.chat_guide_unknown, attention = true), guideDeliveryStatus("unknown"))
        assertNull(guideDeliveryStatus("accepted"))
        assertNull(guideDeliveryStatus(null))
        assertNull(guideDeliveryStatus("other"))
    }

    @Test
    fun followStateDistinguishesGesturePauseFromPassiveUnfollowAndResumesAtBottom() {
        val state = TranscriptFollowState()
        assertTrue(state.follows)
        assertFalse(state.pausedByGesture)

        state.handle(TranscriptFollowState.Event.Pause)
        assertFalse(state.follows)
        assertTrue(state.pausedByGesture)

        // A new live turn must not hijack a user who explicitly dragged up.
        state.handle(TranscriptFollowState.Event.LiveTurnStarted(distanceFromTailPx = 10f, resumeDistancePx = 80f))
        assertFalse(state.follows)

        // Settling away from bottom stays paused; settling within 1 px resumes.
        state.handle(TranscriptFollowState.Event.ScrollEnded(distanceFromBottomPx = 12f))
        assertFalse(state.follows)
        state.handle(TranscriptFollowState.Event.ScrollEnded(distanceFromBottomPx = 0.5f))
        assertTrue(state.follows)
        assertFalse(state.pausedByGesture)

        // Passive unfollow allows live-turn auto-resume when near tail.
        state.handle(TranscriptFollowState.Event.Unfollow)
        assertFalse(state.follows)
        assertFalse(state.pausedByGesture)
        state.handle(TranscriptFollowState.Event.LiveTurnStarted(distanceFromTailPx = 40f, resumeDistancePx = 80f))
        assertTrue(state.follows)
    }

    @Test
    fun followStateHandlesSendAnchoringAndQueuedSends() {
        val state = TranscriptFollowState()
        state.handle(TranscriptFollowState.Event.Pause)

        // Queued sends never hijack reading position.
        state.handle(TranscriptFollowState.Event.Send(queued = true))
        assertFalse(state.follows)
        assertFalse(state.awaitingAnchor)

        // Direct sends resume following and arm anchor capture for the landed user row.
        state.handle(TranscriptFollowState.Event.Send(queued = false))
        assertTrue(state.follows)
        assertTrue(state.awaitingAnchor)
        state.handle(TranscriptFollowState.Event.AnchorableRowArrived("turn-1"))
        assertFalse(state.awaitingAnchor)
        assertEquals("turn-1", state.anchoredRowId)
        state.handle(TranscriptFollowState.Event.ClearAnchor)
        assertNull(state.anchoredRowId)
    }

    @Test
    fun unreadEntryAnchorStartsPausedPositionsLastNonQueuedUserAndRetargetsUntilUserInteracts() {
        val follow = TranscriptFollowState(initialFollows = false)
        assertFalse(follow.follows)
        assertTrue(follow.pausedByGesture)

        // New live turn must not hijack an unread opening that paused follow.
        follow.handle(TranscriptFollowState.Event.LiveTurnStarted(distanceFromTailPx = 10f, resumeDistancePx = 80f))
        assertFalse(follow.follows)

        val tracker = UnreadEntryAnchorTracker(initiallyUnread = true)
        val cached = listOf(
            ChatEntry.User("u1", "First", TurnIdentity("Me")),
            ChatEntry.Assistant.prose("a1", MarkdownBlocks(listOf("Reply 1"), streaming = false), TurnIdentity("Agent")),
            ChatEntry.User("u2", "Second", TurnIdentity("Me")),
            ChatEntry.Assistant.prose("a2", MarkdownBlocks(listOf("Reply 2"), streaming = false), TurnIdentity("Agent")),
            ChatEntry.User("u-queued", "Queued follow-up", TurnIdentity("Me"), delivery = Delivery.Queued),
        )
        assertEquals(UnreadEntryAnchorTracker.Action.AnchorToUser("u2"), tracker.resolve(cached, synchronized = false))
        assertTrue(tracker.active)
        // Initial pending-permission jump is suppressed once for an unread open.
        assertTrue(tracker.consumeInitialPermissionSuppression())
        assertFalse(tracker.consumeInitialPermissionSuppression())

        // Live sync delivers a newer unread user turn -> re-targets once and completes.
        val live = cached + listOf(
            ChatEntry.User("u3", "Third", TurnIdentity("Me")),
            ChatEntry.Assistant.prose("a3", MarkdownBlocks(listOf("Reply 3"), streaming = false), TurnIdentity("Agent")),
        )
        assertEquals(UnreadEntryAnchorTracker.Action.AnchorToUser("u3"), tracker.resolve(live, synchronized = true))
        assertFalse(tracker.active)
        assertEquals(UnreadEntryAnchorTracker.Action.None, tracker.resolve(live, synchronized = true))

        // Cancelling after user drag prevents a later live sync from hijacking.
        val interacted = UnreadEntryAnchorTracker(initiallyUnread = true)
        assertEquals(UnreadEntryAnchorTracker.Action.AnchorToUser("u2"), interacted.resolve(cached, synchronized = false))
        interacted.cancel()
        assertEquals(UnreadEntryAnchorTracker.Action.None, interacted.resolve(live, synchronized = true))

        // Unread conversation with no user turns falls back to bottom once synchronized.
        val systemOnly = UnreadEntryAnchorTracker(initiallyUnread = true)
        val assistantOnly = listOf(
            ChatEntry.Assistant.prose("a1", MarkdownBlocks(listOf("Scheduled output"), streaming = false), TurnIdentity("Agent")),
        )
        assertEquals(UnreadEntryAnchorTracker.Action.None, systemOnly.resolve(assistantOnly, synchronized = false))
        assertEquals(UnreadEntryAnchorTracker.Action.FallbackToBottom, systemOnly.resolve(assistantOnly, synchronized = true))
    }

    @Test
    fun scrollMotionIsFrameRateIndependentAndSnapsSubPixelRemainders() {
        // Two 120 Hz frames must match one 60 Hz frame for exponential convergence.
        val one60Hz = TranscriptScrollMotion.advance(0.0, 200.0, elapsedSeconds = 1.0 / 60.0)
        val first120Hz = TranscriptScrollMotion.advance(0.0, 200.0, elapsedSeconds = 1.0 / 120.0)
        val two120Hz = TranscriptScrollMotion.advance(first120Hz, 200.0, elapsedSeconds = 1.0 / 120.0)
        assertTrue("Expected 60Hz ($one60Hz) and 2x120Hz ($two120Hz) to match", abs(one60Hz - two120Hz) < 1e-6)

        // Sub-pixel remainder snaps cleanly to target instead of stalling.
        assertEquals(100.0, TranscriptScrollMotion.advance(99.6, 100.0, elapsedSeconds = 1.0 / 120.0, minimumStepPx = 1.0), 0.0)

        // Adaptive commit cadence scales smoothly from 48 ms to 96 ms.
        assertEquals(48L, TranscriptScrollMotion.commitIntervalMs(0))
        assertEquals(72L, TranscriptScrollMotion.commitIntervalMs(128))
        assertEquals(96L, TranscriptScrollMotion.commitIntervalMs(5_000))
    }

    @Test
    fun bottomAnchoredGeometryComputesDistanceTopAlignmentAndVisibility() {
        // At bottom (or empty), distance is 0.
        assertEquals(
            0f,
            BottomAnchoredTranscriptGeometry.distanceFromBottomPx(
                canScrollBackward = false,
                totalItemsCount = 10,
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 0,
                tailItemOffset = 0,
            ),
            0f,
        )
        // Inside index 0 (transcript-end), scroll offset is the exact pixel distance.
        assertEquals(
            4f,
            BottomAnchoredTranscriptGeometry.distanceFromBottomPx(
                canScrollBackward = true,
                totalItemsCount = 10,
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 4,
                tailItemOffset = -4,
            ),
            0f,
        )
        // Index 0 pushed into beforeContentPadding (behind composer) reports exact distance.
        assertEquals(
            120f,
            BottomAnchoredTranscriptGeometry.distanceFromBottomPx(
                canScrollBackward = true,
                totalItemsCount = 10,
                firstVisibleItemIndex = 1,
                firstVisibleItemScrollOffset = 114,
                tailItemOffset = -120,
                endAnchorHeightPx = 6,
            ),
            0f,
        )
        // Zero-padding fallback when index 0 scrolled just off screen.
        assertEquals(
            36f,
            BottomAnchoredTranscriptGeometry.distanceFromBottomPx(
                canScrollBackward = true,
                totalItemsCount = 10,
                firstVisibleItemIndex = 1,
                firstVisibleItemScrollOffset = 30,
                tailItemOffset = null,
                endAnchorHeightPx = 6,
            ),
            0f,
        )
        // Farther up in history reports MAX_VALUE.
        assertEquals(
            Float.MAX_VALUE,
            BottomAnchoredTranscriptGeometry.distanceFromBottomPx(
                canScrollBackward = true,
                totalItemsCount = 10,
                firstVisibleItemIndex = 5,
                firstVisibleItemScrollOffset = 20,
                tailItemOffset = null,
                endAnchorHeightPx = 6,
            ),
            0f,
        )

        // Unread top-alignment: row (size 150) sitting at offset 0 in a 780px viewport moves up
        // to offset 630 via a -630px scroll toward the tail.
        assertEquals(-630f, BottomAnchoredTranscriptGeometry.alignTopScrollDeltaPx(rowOffsetPx = 0, rowSizePx = 150, visibleHeightPx = 780), 0f)
        // Already aligned flush at top edge requires zero scroll.
        assertEquals(0f, BottomAnchoredTranscriptGeometry.alignTopScrollDeltaPx(rowOffsetPx = 630, rowSizePx = 150, visibleHeightPx = 780), 0f)
        // Oversized bubble taller than the viewport scrolls forward (+120px) so its top sits below the header.
        assertEquals(120f, BottomAnchoredTranscriptGeometry.alignTopScrollDeltaPx(rowOffsetPx = 0, rowSizePx = 900, visibleHeightPx = 780), 0f)

        // Older history edge sits at the highest indices.
        assertFalse(BottomAnchoredTranscriptGeometry.nearOlderHistoryEdge(totalItemsCount = 20, topmostVisibleIndex = 10))
        assertTrue(BottomAnchoredTranscriptGeometry.nearOlderHistoryEdge(totalItemsCount = 20, topmostVisibleIndex = 17))
        assertFalse(BottomAnchoredTranscriptGeometry.nearOlderHistoryEdge(totalItemsCount = 0, topmostVisibleIndex = null))

        // Full-visibility check in bottom-up coordinates [0, visibleHeightPx].
        assertTrue(BottomAnchoredTranscriptGeometry.isFullyVisible(rowOffsetPx = 10, rowSizePx = 200, visibleHeightPx = 780))
        assertFalse(BottomAnchoredTranscriptGeometry.isFullyVisible(rowOffsetPx = -1, rowSizePx = 200, visibleHeightPx = 780))
        assertFalse(BottomAnchoredTranscriptGeometry.isFullyVisible(rowOffsetPx = 600, rowSizePx = 200, visibleHeightPx = 780))
    }

    @Test
    fun anchorCorrectionPinsTopEdgeAcrossExpandCollapseAndOffscreenJumps() {
        val disclosure = BottomAnchoredRowAnchor(key = "a1#worked", offsetPx = 352, sizePx = 48)
        // Expanding 180px of children below moves the disclosure up to offset 532 -> shift +180px.
        assertEquals(
            AnchorCorrection.ShiftBy(180f),
            BottomAnchoredTranscriptGeometry.anchorCorrection(disclosure, currentIndex = 6, currentOffsetPx = 532, currentSizePx = 48),
        )
        // Collapsing 180px below pulls the disclosure down to offset 172 -> shift -180px.
        assertEquals(
            AnchorCorrection.ShiftBy(-180f),
            BottomAnchoredTranscriptGeometry.anchorCorrection(disclosure, currentIndex = 3, currentOffsetPx = 172, currentSizePx = 48),
        )
        // Variable-height card (PlanCard) growing from 300px to 600px keeps its header (top edge) fixed.
        val plan = BottomAnchoredRowAnchor(key = "a1:content:plan", offsetPx = 200, sizePx = 300)
        assertEquals(
            AnchorCorrection.ShiftBy(300f),
            BottomAnchoredTranscriptGeometry.anchorCorrection(plan, currentIndex = 4, currentOffsetPx = 200, currentSizePx = 600),
        )
        // Already aligned top edge settles with zero scroll.
        assertEquals(
            AnchorCorrection.Settled,
            BottomAnchoredTranscriptGeometry.anchorCorrection(disclosure, currentIndex = 3, currentOffsetPx = 352, currentSizePx = 48),
        )
        // Pushed completely off the top of the viewport snaps to index at offset 0 for immediate shift.
        assertEquals(
            AnchorCorrection.JumpToItem(index = 23, scrollOffsetPx = 0),
            BottomAnchoredTranscriptGeometry.anchorCorrection(disclosure, currentIndex = 23, currentOffsetPx = null, currentSizePx = null),
        )
        // Partially off-bottom row snaps directly back to its negative offset.
        val partiallyHidden = BottomAnchoredRowAnchor(key = "a1#worked", offsetPx = -20, sizePx = 48)
        assertEquals(
            AnchorCorrection.JumpToItem(index = 4, scrollOffsetPx = 20),
            BottomAnchoredTranscriptGeometry.anchorCorrection(partiallyHidden, currentIndex = 4, currentOffsetPx = null, currentSizePx = null),
        )
        // Removed row settles without scrolling.
        assertEquals(
            AnchorCorrection.Settled,
            BottomAnchoredTranscriptGeometry.anchorCorrection(disclosure, currentIndex = -1, currentOffsetPx = null, currentSizePx = null),
        )
    }

    @Test
    fun anchorRestorerCompensatesBeforeDrawAndCancelsOffscreenIntermediateFrame() {
        val restorer = TranscriptAnchorRestorer()
        var layoutRequests = 0
        val anchor = BottomAnchoredRowAnchor(key = "a1#worked", offsetPx = 352, sizePx = 48)

        // 1) Pre-draw fires before LazyColumn rebuild commits: waits without touching scroll.
        restorer.arm(anchor, currentGeneration = 1, expectListRebuild = true) { layoutRequests++ }
        assertEquals(1, layoutRequests)
        var shifted = 0f
        var jumped: Pair<Int, Int>? = null
        val earlyProceed = restorer.onPreDraw(
            currentGeneration = 1,
            indexOf = { 3 },
            visibleRow = { TranscriptAnchorRestorer.RowMetrics(352, 48) },
            dispatchRawDelta = { d -> shifted += d; d },
            requestScrollToItem = { i, o -> jumped = i to o },
            requestLayout = { layoutRequests++ },
        )
        assertTrue("Unchanged pre-rebuild frame must still draw", earlyProceed)
        assertTrue("Restorer must remain armed until rebuilt generation arrives", restorer.isArmed)
        assertEquals(0f, shifted, 0f)
        assertNull(jumped)
        assertEquals(2, layoutRequests)

        // 2) Rebuilt generation pushes row off-top: cancels draw and jumps to new index.
        var currentRow: TranscriptAnchorRestorer.RowMetrics? = null
        val offscreenProceed = restorer.onPreDraw(
            currentGeneration = 2,
            indexOf = { 23 },
            visibleRow = { currentRow },
            dispatchRawDelta = { d -> shifted += d; d },
            requestScrollToItem = { i, o ->
                jumped = i to o
                // Next layout pass will place index 23 at offset 0.
                currentRow = TranscriptAnchorRestorer.RowMetrics(offsetPx = -o, sizePx = 48)
            },
            requestLayout = { layoutRequests++ },
        )
        assertFalse("Offscreen intermediate frame must be cancelled before draw", offscreenProceed)
        assertEquals(23 to 0, jumped)
        assertTrue(restorer.isArmed)

        // 3) Immediate re-traversal shifts the row from offset 0 up to offset 352 and proceeds to draw.
        val restoredProceed = restorer.onPreDraw(
            currentGeneration = 2,
            indexOf = { 23 },
            visibleRow = { currentRow },
            dispatchRawDelta = { d ->
                shifted += d
                currentRow = currentRow?.let { it.copy(offsetPx = it.offsetPx - d.toInt()) }
                d
            },
            requestScrollToItem = { _, _ -> throw AssertionError("Unexpected second jump") },
            requestLayout = { layoutRequests++ },
        )
        assertTrue("Restored pass must draw immediately", restoredProceed)
        assertFalse("Restorer must disarm once settled", restorer.isArmed)
        assertEquals(-352f, shifted, 0f)
        assertEquals(352, currentRow?.offsetPx)

        // 4) Non-structural card growth (PlanCard) restores top edge without a list generation bump.
        val plan = BottomAnchoredRowAnchor(key = "a1:content:plan", offsetPx = 200, sizePx = 300)
        restorer.arm(plan, currentGeneration = 2, expectListRebuild = false) { layoutRequests++ }
        var planRow = TranscriptAnchorRestorer.RowMetrics(offsetPx = 200, sizePx = 560)
        var planDelta = 0f
        val planProceed = restorer.onPreDraw(
            currentGeneration = 2,
            indexOf = { 4 },
            visibleRow = { planRow },
            dispatchRawDelta = { d ->
                planDelta += d
                planRow = planRow.copy(offsetPx = planRow.offsetPx - d.toInt())
                d
            },
            requestScrollToItem = { _, _ -> throw AssertionError("Unexpected jump") },
            requestLayout = { layoutRequests++ },
        )
        assertTrue(planProceed)
        assertFalse(restorer.isArmed)
        assertEquals(260f, planDelta, 0f)
        assertEquals(plan.topEdgePx, planRow.offsetPx + planRow.sizePx)

        // 5) Clamped collapse at bottom edge stops cleanly without looping.
        restorer.arm(anchor, currentGeneration = 2, expectListRebuild = true) { layoutRequests++ }
        var collapsedRow = TranscriptAnchorRestorer.RowMetrics(offsetPx = 120, sizePx = 48)
        var clampCalls = 0
        val clampedProceed = restorer.onPreDraw(
            currentGeneration = 3,
            indexOf = { 3 },
            visibleRow = { collapsedRow },
            dispatchRawDelta = { _ ->
                clampCalls++
                // Clamped at bottom: only 80px available before hitting index 0.
                val applied = if (clampCalls == 1) -80f else 0f
                collapsedRow = collapsedRow.copy(offsetPx = collapsedRow.offsetPx - applied.toInt())
                applied
            },
            requestScrollToItem = { _, _ -> throw AssertionError("Unexpected jump") },
            requestLayout = { layoutRequests++ },
        )
        assertTrue(clampedProceed)
        assertFalse(restorer.isArmed)
        assertEquals(200, collapsedRow.offsetPx)
        assertEquals(2, clampCalls)
    }

    @Test
    fun streamDeferralAppliesHysteresisAndNeverHidesPendingPermissions() {
        val deferral = TranscriptStreamDeferral()
        val streaming = setOf("turn-1")

        // Visible row stays active even when not following.
        val visible = listOf(TranscriptStreamDeferral.RowBounds("turn-1", topPx = 400, bottomPx = 600, deferrable = true))
        val u1 = deferral.update(streaming, visible, viewportTopPx = 0, viewportBottomPx = 1000, freezeMarginPx = 80, resumeMarginPx = 160, following = false)
        assertTrue(u1.deferred.isEmpty())

        // Moving beyond 80px freeze margin freezes the streaming group.
        val far = listOf(TranscriptStreamDeferral.RowBounds("turn-1", topPx = 1100, bottomPx = 1300, deferrable = true))
        val u2 = deferral.update(streaming, far, viewportTopPx = 0, viewportBottomPx = 1000, freezeMarginPx = 80, resumeMarginPx = 160, following = false)
        assertEquals(setOf("turn-1"), u2.deferred)
        assertEquals(setOf("turn-1"), u2.newlyFrozen)

        // Returning into the 80..160px resume band unfreezes proactively before reaching the screen.
        val approaching = listOf(TranscriptStreamDeferral.RowBounds("turn-1", topPx = 1120, bottomPx = 1320, deferrable = true))
        val u3 = deferral.update(streaming, approaching, viewportTopPx = 0, viewportBottomPx = 1000, freezeMarginPx = 80, resumeMarginPx = 160, following = false)
        assertTrue(u3.deferred.isEmpty())
        assertEquals(setOf("turn-1"), u3.newlyResumed)

        // applyDeferral freezes prose updates but immediately lets pending permission attention through.
        val frozen = ChatEntry.Assistant.prose("turn-1", MarkdownBlocks(listOf("old"), streaming = true), TurnIdentity("Agent"), working = true)
        val liveProse = ChatEntry.Assistant.prose("turn-1", MarkdownBlocks(listOf("old + lots of new text"), streaming = true), TurnIdentity("Agent"), working = true)
        val deferredResult = TranscriptStreamDeferral.applyDeferral(listOf(liveProse), setOf("turn-1"), mapOf("turn-1" to frozen))
        assertSame(frozen, deferredResult.single())

        val permTool = TurnItem.Tool(
            id = "tool-1",
            kind = "execute",
            title = "Run command",
            status = "in_progress",
            permission = ToolPermission(
                requestId = "req-1",
                pending = true,
                options = listOf(PermissionOption("allow", "Allow", "allow_once")),
            ),
        )
        val liveWithPermission = ChatEntry.Assistant(
            id = "turn-1",
            layout = TurnLayout.build("turn-1", listOf(permTool), finished = false),
            prose = emptyMap(),
            who = TurnIdentity("Agent"),
            working = true,
        )
        val attentionResult = TranscriptStreamDeferral.applyDeferral(listOf(liveWithPermission), setOf("turn-1"), mapOf("turn-1" to frozen))
        assertSame(liveWithPermission, attentionResult.single())
    }

    @Test
    fun heightCacheTracksWidthAndVersionAndPrunesStaleIds() {
        val cache = TranscriptHeightCache()
        val k1 = TranscriptHeightKey(id = "row-1", version = 1, widthPx = 1080)
        cache.put(k1, 140)
        assertEquals(140, cache.get(k1))
        assertNull(cache.get(k1.copy(widthPx = 720)))
        assertNull(cache.get(k1.copy(version = 2)))

        cache.put(TranscriptHeightKey(id = "row-2", version = 1, widthPx = 1080), 88)
        cache.prune(setOf("row-1"))
        assertEquals(1, cache.size)
        assertEquals(140, cache.get(k1))
    }

    @Test
    fun rowDiffDetectsInsertsDeletesAndNeighbourKeyChanges() {
        data class Row(override val id: Any, override val neighbourKey: String, val version: Int) : DiffableTranscriptRow
        val prev = listOf(Row("a", "user", 1), Row("b", "md", 1), Row("c", "md", 1))
        val next = listOf(Row("a", "user", 1), Row("x", "tool", 1), Row("c", "md", 1))
        val diff = TranscriptRowDiff.compute(prev, next)
        assertEquals(listOf("x"), diff.inserted)
        assertEquals(listOf("b"), diff.deleted)
        // `c` kept its own content, but its preceding row changed from "md" to "tool".
        assertEquals(listOf("c"), diff.reconfigured)
    }

    @Test
    fun historyPrependDetectorIdentifiesPrependsWithoutConfusingAppends() {
        val a = ChatEntry.User("a", "first", TurnIdentity("Me"))
        val b = ChatEntry.User("b", "second", TurnIdentity("Me"))
        val old1 = ChatEntry.User("old-1", "earlier", TurnIdentity("Me"))
        val c = ChatEntry.User("c", "newest", TurnIdentity("Me"))

        assertTrue(HistoryPrependDetector.isPrepend(listOf(a, b), listOf(old1, a, b)))
        assertFalse(HistoryPrependDetector.isPrepend(listOf(a, b), listOf(a, b, c)))
        assertFalse(HistoryPrependDetector.isPrepend(emptyList(), listOf(a, b)))
    }

    @Test
    fun textRevealPacesStreamingAndNeverSplitsSurrogatePairs() {
        val reveal = TranscriptTextReveal()
        val emoji = "\uD83D\uDE80" // rocket emoji (2 UTF-16 code units)
        reveal.receive("Hello $emoji world", animate = true, atSeconds = 1.0)
        assertEquals("", reveal.shown)
        assertTrue(reveal.hasPending)

        reveal.advance(atSeconds = 1.016)
        assertTrue(reveal.shown.isNotEmpty())
        assertFalse("Shown text must never end on an unpaired high surrogate", Character.isHighSurrogate(reveal.shown.last()))

        // Non-prefix correction snaps immediately.
        reveal.receive("Corrected text", animate = true, atSeconds = 1.05)
        assertEquals("Corrected text", reveal.shown)
        assertFalse(reveal.hasPending)
    }

    @Test
    fun streamPacerRevealsOnlyTheLiveTailAndHoldsCompletionUntilItDrains() {
        fun turn(text: String, streaming: Boolean, tool: Boolean = false) = SessionMessage(
            id = "a", role = "assistant", text = text, streaming = streaming,
            items = listOfNotNull(
                TurnItem.Text("early", "Earlier prose"),
                TurnItem.Text("tail", text),
                TurnItem.Tool("t", "read", "Read", "completed").takeIf { tool },
            ),
        )
        fun SessionMessage.text(id: String) = (items.first { it.id == id } as TurnItem.Text).text
        val pacer = TranscriptStreamPacer()

        // The opening snapshot shows as received.
        pacer.receive(listOf(turn("Hel", streaming = true)), animate = true, atSeconds = 0.0)
        assertEquals("Hel", pacer.presentation().single().text("tail"))
        assertFalse(pacer.hasPending)

        // A live burst is revealed gradually; the finished snapshot keeps reading as streaming.
        pacer.receive(listOf(turn("Hello, streaming world", streaming = false)), animate = true, atSeconds = 0.1)
        assertEquals("Hel", pacer.presentation().single().text("tail"))
        assertTrue(pacer.presentation().single().streaming)
        pacer.advance(atSeconds = 0.148)
        val partial = pacer.presentation().single()
        assertTrue(partial.text("tail").length in 4 until "Hello, streaming world".length)
        assertEquals("Earlier prose", partial.text("early"))
        assertTrue("Completion folding waits for the visible tail", partial.streaming)

        var at = 0.148
        while (pacer.hasPending) { at += 0.048; pacer.advance(atSeconds = at) }
        val done = pacer.presentation().single()
        assertEquals("Hello, streaming world", done.text("tail"))
        assertFalse(done.streaming)

        // Prose that stops being the tail (a tool step arrived) snaps instead of pacing.
        pacer.receive(listOf(turn("Hello, streaming world", streaming = true)), animate = true, atSeconds = at)
        pacer.receive(listOf(turn("Hello, streaming world and more", streaming = true, tool = true)), animate = true, atSeconds = at + 0.05)
        assertEquals("Hello, streaming world and more", pacer.presentation().single().text("tail"))
        assertFalse(pacer.hasPending)

        // Disabled animations show every update immediately.
        val still = TranscriptStreamPacer()
        still.receive(listOf(turn("A", streaming = true)), animate = false, atSeconds = 0.0)
        still.receive(listOf(turn("A longer reply", streaming = true)), animate = false, atSeconds = 0.05)
        assertEquals("A longer reply", still.presentation().single().text("tail"))
    }

    @Test
    fun streamPacerRevealsStreamingThoughtDeltasAndFlushesWhenToolFollows() {
        val pacer = TranscriptStreamPacer()
        fun thoughtTurn(items: List<TurnItem>, streaming: Boolean) = SessionMessage(
            id = "a1",
            role = "assistant",
            text = "",
            streaming = streaming,
            items = items,
        )
        fun SessionMessage.thoughtText(id: String) =
            items.filterIsInstance<TurnItem.Thought>().single { it.id == id }.text

        // First snapshot establishes the initial turn without animating history.
        pacer.receive(listOf(thoughtTurn(listOf(TurnItem.Thought("th-1", "Check")), streaming = true)), animate = true, atSeconds = 0.0)
        assertEquals("Check", pacer.presentation().single().thoughtText("th-1"))

        // Incremental streaming delta on the tail thought paces smoothly.
        pacer.receive(
            listOf(thoughtTurn(listOf(TurnItem.Thought("th-1", "Check the layout and streaming path thoroughly.")), streaming = true)),
            animate = true,
            atSeconds = 0.05,
        )
        assertTrue(pacer.hasPending)
        pacer.advance(0.082)
        val mid = pacer.presentation().single()
        assertTrue(mid.streaming)
        assertTrue(mid.thoughtText("th-1").length > "Check".length)
        assertTrue(mid.thoughtText("th-1").length < "Check the layout and streaming path thoroughly.".length)

        // Once a tool call follows the thought, the thought flushes immediately.
        pacer.receive(
            listOf(
                thoughtTurn(
                    listOf(
                        TurnItem.Thought("th-1", "Check the layout and streaming path thoroughly."),
                        TurnItem.Tool("tc-1", "read", "Read TurnLayout.kt", "in_progress", "TurnLayout.kt"),
                    ),
                    streaming = true,
                ),
            ),
            animate = true,
            atSeconds = 0.12,
        )
        assertFalse(pacer.hasPending)
        assertEquals("Check the layout and streaming path thoroughly.", pacer.presentation().single().thoughtText("th-1"))
    }

    @Test
    fun markdownStoreCachesParsedBlocksClassifiesContentTypesAndPreExtractsTablesAndCode() {
        val paragraph = "A plain paragraph with `inline` code."
        val heading = "## Architecture"
        val code = "```kotlin\nval answer = 42\n```"
        val table = "| A | B |\n| - | - |\n| 1 | 2 |"
        val mermaid = "```mermaid\ngraph TD\n  A --> B\n```"

        val p1 = ChatMarkdownStore.getOrParse(paragraph)
        val p2 = ChatMarkdownStore.getOrParse(paragraph)
        assertSame("Expected O(1) cache hit returning identical ParsedMarkdownBlock", p1, p2)
        assertEquals("md-paragraph", p1.contentType)
        assertNull(p1.table)
        assertNull(p1.codeFence)
        assertNull(p1.mermaidSource)

        assertEquals("md-heading", ChatMarkdownStore.getOrParse(heading).contentType)

        val parsedCode = ChatMarkdownStore.getOrParse(code)
        assertEquals("md-code", parsedCode.contentType)
        val fence = parsedCode.codeFence
        assertNotNull(fence)
        assertEquals("kotlin", fence!!.language)
        assertEquals("val answer = 42", fence.code)

        val parsedTable = ChatMarkdownStore.getOrParse(table)
        assertEquals("md-table", parsedTable.contentType)
        assertNotNull(parsedTable.table)
        assertEquals(2, parsedTable.table!!.columnCount)

        val parsedMermaid = ChatMarkdownStore.getOrParse(mermaid)
        assertEquals("md-mermaid", parsedMermaid.contentType)
        assertNotNull(parsedMermaid.mermaidSource)
    }

    @Test
    fun boundedLruCacheEvictsByCountAndWeight() {
        val cache = BoundedLruCache<String, String>(maxEntries = 3, maxWeight = 10) { _, v -> v.length }
        cache.put("a", "1234")
        cache.put("b", "5678")
        // Touch "a" so "b" becomes least-recently-used.
        assertEquals("1234", cache.get("a"))
        cache.put("c", "9012") // total would be 12 > 10 -> evicts LRU ("b")
        assertNull(cache.get("b"))
        assertEquals("1234", cache.get("a"))
        assertEquals("9012", cache.get("c"))
    }

    @Test
    fun transcriptTapExclusionIsolatesPointersAndConsumesOnce() {
        val exclusion = TranscriptTapExclusion()
        val first = PointerId(1L)
        val second = PointerId(2L)

        assertFalse(exclusion.consumeExcluded(first))

        exclusion.exclude(first)
        assertFalse(exclusion.consumeExcluded(second))
        assertTrue(exclusion.consumeExcluded(first))
        assertFalse(exclusion.consumeExcluded(first))

        exclusion.exclude(first)
        exclusion.exclude(second)
        assertTrue(exclusion.consumeExcluded(first))
        assertTrue(exclusion.consumeExcluded(second))
    }
}
