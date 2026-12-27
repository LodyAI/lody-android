package app.lody.android.home

import app.lody.android.runtime.CatalogProject
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.PinSection
import app.lody.android.runtime.StatusClock
import app.lody.android.runtime.StatusTier
import app.lody.android.runtime.StatusView
import app.lody.android.runtime.StatusViewCommand
import app.lody.android.runtime.StatusViewLayout
import app.lody.android.runtime.StatusViewPinGroup
import app.lody.android.runtime.StatusViewRow
import app.lody.android.runtime.StatusViewScope
import app.lody.android.runtime.StatusViewTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class HomeOptimisticHoldsTest {
    private val workspace = workspaceHoldKey("u1", "w1")

    @Before fun setUpClock() {
        StatusClock.observe(10_000L, System.currentTimeMillis())
    }

    @After fun resetClock() {
        StatusClock.reset()
    }

    private fun session(
        id: String,
        at: Long = 1_000L,
        pinned: Boolean = false,
        pinSectionId: String? = null,
        snoozedUntil: Long? = null,
        settledAt: Long? = null,
        archived: Boolean = false,
        parentSessionId: String? = null,
        openedBySessionId: String? = null,
        openedByRootSessionId: String? = null,
    ) = CatalogSession(
        id = id,
        machineId = "m1",
        projectId = "p1",
        title = "Chat $id",
        status = "idle",
        archived = archived,
        pinned = pinned,
        createdAt = "2026-11-01T00:00:00Z",
        lastMessageAt = at,
        snoozedUntil = snoozedUntil,
        settledAt = settledAt,
        pinSectionId = pinSectionId,
        parentSessionId = parentSessionId,
        openedBySessionId = openedBySessionId,
        openedByRootSessionId = openedByRootSessionId,
        userId = "u1",
    )

    private fun row(
        id: String,
        tier: StatusTier,
        children: List<StatusViewRow> = emptyList(),
        snoozedUntil: Long? = null,
        woken: Boolean = false,
        idle: Boolean = false,
    ) = StatusViewRow(
        id = id,
        tier = tier,
        children = children,
        activityAt = 1_000L,
        snoozedUntil = snoozedUntil,
        woken = woken,
        idle = idle,
        canManage = true,
        canPrefer = true,
    )

    private fun baseSnapshot(
        layout: StatusViewLayout = StatusViewLayout(
            pinned = listOf(
                StatusViewPinGroup(null, null, listOf(row("pin1", StatusTier.Pinned))),
                StatusViewPinGroup("sec1", "Release", listOf(row("pin2", StatusTier.Pinned))),
            ),
            focus = listOf(
                row("f1", StatusTier.Focus),
                row("f2", StatusTier.Focus, woken = true, idle = true),
            ),
            later = listOf(
                row("l1", StatusTier.Later, snoozedUntil = 20_000L),
                row("l2", StatusTier.Later, snoozedUntil = 80_000L),
            ),
            settled = listOf(row("s1", StatusTier.Settled)),
        ),
        sessions: List<CatalogSession> = listOf(
            session("pin1", pinned = true),
            session("pin2", pinned = true, pinSectionId = "sec1"),
            session("f1", 2_000L),
            session("f2", 3_000L),
            session("l1", snoozedUntil = 20_000L),
            session("l2", snoozedUntil = 80_000L),
            session("s1", settledAt = 900L),
        ),
        parents: Map<String, String> = emptyMap(),
    ): CatalogSnapshot = CatalogSnapshot(
        revision = 1L,
        projects = listOf(CatalogProject("p1", "m1", "Lody", "/lody")),
        sessions = sessions,
        machineIds = listOf("m1"),
        statusView = StatusView(mine = layout, team = layout, nowMs = 10_000L, sectionsLoaded = true, parents = parents),
        pinSections = listOf(PinSection("sec1", "Release", "a0")),
    )

    @Test fun settleHoldPlacesTargetAtFrontOfSettledAndPromotesUntargetedChildren() {
        val layout = StatusViewLayout(
            focus = listOf(
                row("parent", StatusTier.Focus, children = listOf(row("kid1", StatusTier.Focus), row("kid2", StatusTier.Focus))),
                row("other", StatusTier.Focus),
            ),
            settled = listOf(row("oldSettled", StatusTier.Settled)),
        )
        val snapshot = baseSnapshot(
            layout = layout,
            sessions = listOf(
                session("parent"),
                session("kid1", openedBySessionId = "parent"),
                session("kid2", openedBySessionId = "parent"),
                session("other"),
                session("oldSettled", settledAt = 500L),
            ),
            parents = mapOf("kid1" to "parent", "kid2" to "parent"),
        )

        // Only parent settled (!includeOpened): children promote cleanly in Focus right above "other".
        val (holdsOnly, tokenOnly) = HomeOptimisticHolds().add(
            workspace,
            HoldAction.Settle("parent", setOf("parent")),
            snapshot,
            StatusViewScope.Mine,
        )
        val appliedOnly = holdsOnly.apply(snapshot, workspace)!!
        val settledOnly = appliedOnly.statusView!!.mine.settled
        assertEquals(listOf("parent", "oldSettled"), settledOnly.map { it.id })
        assertTrue(settledOnly.first().children.isEmpty())
        assertEquals(StatusTier.Settled, settledOnly.first().tier)
        assertNull(settledOnly.first().snoozedUntil)
        assertFalse(settledOnly.first().woken)
        assertEquals(listOf("kid1", "kid2", "other"), appliedOnly.statusView.mine.focus.map { it.id })
        assertTrue(appliedOnly.sessions.first { it.id == "parent" }.settledAt != null)
        assertNull(appliedOnly.sessions.first { it.id == "kid1" }.settledAt)

        // With includeOpened = true: parent carries both children into Settled.
        val (holdsAll, _) = HomeOptimisticHolds().add(
            workspace,
            HoldAction.Settle("parent", setOf("parent", "kid1", "kid2")),
            snapshot,
            StatusViewScope.Mine,
        )
        val appliedAll = holdsAll.apply(snapshot, workspace)!!
        assertEquals(listOf("parent", "oldSettled"), appliedAll.statusView!!.mine.settled.map { it.id })
        assertEquals(listOf("kid1", "kid2"), appliedAll.statusView.mine.settled.first().children.map { it.id })
        assertTrue(appliedAll.statusView.mine.settled.first().children.all { it.tier == StatusTier.Settled })
        assertEquals(listOf("other"), appliedAll.statusView.mine.focus.map { it.id })

        // Release rolls back immediately.
        assertEquals(snapshot, holdsOnly.release(tokenOnly).apply(snapshot, workspace))
    }

    @Test fun settleHoldUnpinsPinnedRowAndPromotesCarriedUnpinnedChildrenToFocus() {
        val layout = StatusViewLayout(
            pinned = listOf(
                StatusViewPinGroup(
                    null,
                    null,
                    listOf(
                        row(
                            "pRoot",
                            StatusTier.Pinned,
                            children = listOf(
                                row("carriedKid", StatusTier.Pinned),
                                row("pinnedKid", StatusTier.Pinned),
                            ),
                        ),
                    ),
                ),
            ),
            focus = listOf(row("f1", StatusTier.Focus)),
        )
        val snapshot = baseSnapshot(
            layout = layout,
            sessions = listOf(
                session("pRoot", pinned = true),
                session("carriedKid", openedBySessionId = "pRoot", pinned = false),
                session("pinnedKid", openedBySessionId = "pRoot", pinned = true),
                session("f1"),
            ),
        )
        val (holds, _) = HomeOptimisticHolds().add(
            workspace,
            HoldAction.Settle("pRoot", setOf("pRoot")),
            snapshot,
            StatusViewScope.Mine,
        )
        val applied = holds.apply(snapshot, workspace)!!
        val mine = applied.statusView!!.mine
        assertEquals(listOf("pRoot"), mine.settled.map { it.id })
        assertFalse(applied.sessions.first { it.id == "pRoot" }.pinned)
        // Carried unpinned child promotes out of pinned into Focus; independently pinned child stays in Pinned.
        assertEquals(listOf("carriedKid", "f1"), mine.focus.map { it.id })
        assertEquals(listOf("pinnedKid"), mine.pinned.single().rows.map { it.id })
    }

    @Test fun arbitraryDepthExtractionPromotesDeepDescendantsWithoutDroppingDepth4() {
        val deepTree = row(
            "d1",
            StatusTier.Pinned,
            children = listOf(
                row(
                    "d2",
                    StatusTier.Pinned,
                    children = listOf(
                        row(
                            "d3",
                            StatusTier.Pinned,
                            children = listOf(
                                row("d4Carried", StatusTier.Pinned),
                                row("d4Pinned", StatusTier.Pinned),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val focusDeepTree = row(
            "f1",
            StatusTier.Focus,
            children = listOf(
                row(
                    "f2",
                    StatusTier.Focus,
                    children = listOf(
                        row(
                            "f3",
                            StatusTier.Focus,
                            children = listOf(row("f4", StatusTier.Focus)),
                        ),
                    ),
                ),
            ),
        )
        val snapshot = baseSnapshot(
            layout = StatusViewLayout(
                pinned = listOf(StatusViewPinGroup(null, null, listOf(deepTree))),
                focus = listOf(focusDeepTree),
            ),
            sessions = listOf(
                session("d1", pinned = true),
                session("d2", openedBySessionId = "d1"),
                session("d3", openedBySessionId = "d2"),
                session("d4Carried", openedBySessionId = "d3"),
                session("d4Pinned", openedBySessionId = "d3", pinned = true),
                session("f1"),
                session("f2", openedBySessionId = "f1"),
                session("f3", openedBySessionId = "f2"),
                session("f4", openedBySessionId = "f3"),
            ),
        )
        val (pinHolds, _) = HomeOptimisticHolds().add(
            workspace,
            HoldAction.Settle("d1", setOf("d1", "d2", "d3")),
            snapshot,
            StatusViewScope.Mine,
        )
        val pinApplied = pinHolds.apply(snapshot, workspace)!!.statusView!!.mine
        assertEquals(listOf("d1"), pinApplied.settled.map { it.id })
        assertEquals(listOf("d2", "d3"), pinApplied.settled.single().children.map { it.id })
        assertEquals(listOf("d4Carried", "f1"), pinApplied.focus.map { it.id })
        assertEquals(listOf("d4Pinned"), pinApplied.pinned.single().rows.map { it.id })

        val (focusHolds, _) = HomeOptimisticHolds().add(
            workspace,
            HoldAction.Settle("f1", setOf("f1", "f2", "f3")),
            snapshot,
            StatusViewScope.Mine,
        )
        val focusApplied = focusHolds.apply(snapshot, workspace)!!.statusView!!.mine
        assertEquals(listOf("f4"), focusApplied.focus.map { it.id })
    }

    @Test fun snoozeAndMoveToFocusHoldsKeepTierOrdersWithoutResorting() {
        val snapshot = baseSnapshot()
        val (snoozeHolds, token) = HomeOptimisticHolds().add(
            workspace,
            HoldAction.Snooze("f1", until = 50_000L, ids = setOf("f1")),
            snapshot,
            StatusViewScope.Mine,
        )
        val snoozed = snoozeHolds.apply(snapshot, workspace)!!
        val later = snoozed.statusView!!.mine.later
        assertEquals(listOf("l1", "f1", "l2"), later.map { it.id })
        assertEquals(50_000L, later[1].snoozedUntil)
        assertEquals(StatusTier.Later, later[1].tier)
        assertEquals(listOf("f2"), snoozed.statusView.mine.focus.map { it.id })

        // Unrelated catalog frame while acknowledged keeps the hold.
        val unrelated = snapshot.copy(revision = 2L, sessions = snapshot.sessions.map { if (it.id == "f2") it.copy(title = "Updated") else it })
        val afterAck = snoozeHolds.acknowledge(token, unrelated, workspace)
        assertFalse(afterAck.isEmpty)
        assertEquals(listOf("l1", "f1", "l2"), afterAck.apply(unrelated, workspace)!!.statusView!!.mine.later.map { it.id })

        // Confirming catalog releases the hold.
        val confirmedLayout = snoozed.statusView.mine
        val confirmed = snapshot.copy(
            revision = 3L,
            statusView = snapshot.statusView!!.copy(mine = confirmedLayout, team = confirmedLayout),
        )
        assertTrue(afterAck.reconcile(confirmed, workspace).isEmpty)

        // MoveToFocus restores a Later row to the front of Focus while preserving Focus order.
        val (focusHolds, _) = HomeOptimisticHolds().add(
            workspace,
            HoldAction.MoveToFocus("l1", setOf("l1")),
            snapshot,
            StatusViewScope.Team,
        )
        val focused = focusHolds.apply(snapshot, workspace)!!
        assertEquals(listOf("l1", "f1", "f2"), focused.statusView!!.team.focus.map { it.id })
        assertEquals(StatusTier.Focus, focused.statusView.team.focus.first().tier)
        assertNull(focused.statusView.team.focus.first().snoozedUntil)
        assertEquals(listOf("l2"), focused.statusView.team.later.map { it.id })
    }

    @Test fun pinningANamedRowWaitsForTheDefaultSection() {
        val before = baseSnapshot()
        val hold = OptimisticHold(1L, workspace, action = HoldAction.SetPinned("pin2", true), baseSnapshot = before)
        assertFalse(hold.isConfirmed(before))
        val after = hold.apply(before)
        assertTrue(hold.isConfirmed(after))
        val named = StatusTarget("pin2", StatusTier.Pinned, pins = ChatListModel.pinPlaces(before.statusView?.team))
        assertTrue(named.canMoveToFocus)
        assertFalse(named.copy(pins = ChatListModel.pinPlaces(after.statusView?.team)).canMoveToFocus)
    }

    @Test fun setPinnedHoldPinsToDefaultSectionAndUnpinsBackToFocus() {
        // Pinning when default section is currently omitted creates default section at index 0.
        val noDefaultLayout = StatusViewLayout(
            pinned = listOf(StatusViewPinGroup("sec1", "Release", listOf(row("pin2", StatusTier.Pinned)))),
            focus = listOf(row("f1", StatusTier.Focus, children = listOf(row("c1", StatusTier.Focus))), row("f2", StatusTier.Focus)),
        )
        val snapshot = baseSnapshot(
            layout = noDefaultLayout,
            sessions = listOf(
                session("pin2", pinned = true, pinSectionId = "sec1"),
                session("f1"),
                session("c1", openedBySessionId = "f1"),
                session("f2"),
            ),
            parents = mapOf("c1" to "f1"),
        )
        val (pinHolds, _) = HomeOptimisticHolds().add(
            workspace,
            HoldAction.SetPinned("f1", pinned = true),
            snapshot,
            StatusViewScope.Mine,
        )
        val pinnedApplied = pinHolds.apply(snapshot, workspace)!!
        assertEquals(listOf(null, "sec1"), pinnedApplied.statusView!!.mine.pinned.map { it.sectionId })
        assertEquals(listOf("f1"), pinnedApplied.statusView.mine.pinned.first().rows.map { it.id })
        assertTrue(pinnedApplied.statusView.mine.pinned.first().rows.single().children.isEmpty())
        assertTrue(pinnedApplied.sessions.first { it.id == "f1" }.pinned)
        assertEquals(listOf("c1", "f2"), pinnedApplied.statusView.mine.focus.map { it.id })

        // Rejoining the same section restores nesting.
        val (unpinHolds, _) = HomeOptimisticHolds().add(
            workspace,
            HoldAction.SetPinned("f1", pinned = false),
            pinnedApplied,
            StatusViewScope.Mine,
        )
        val unpinnedApplied = unpinHolds.apply(pinnedApplied, workspace)!!
        assertEquals(listOf("sec1"), unpinnedApplied.statusView!!.mine.pinned.map { it.sectionId })
        assertEquals(listOf("f1", "f2"), unpinnedApplied.statusView.mine.focus.map { it.id })
        assertEquals(listOf("c1"), unpinnedApplied.statusView.mine.focus.first().children.map { it.id })
        assertFalse(unpinnedApplied.sessions.first { it.id == "f1" }.pinned)
    }

    @Test fun undoAfterSettlingDoesNotFlashToSettledWhileInFlight() {
        val snapshot = baseSnapshot()
        // 1. Settle f1 (acknowledged, waiting for catalog).
        val (h1, t1) = HomeOptimisticHolds().add(
            workspace,
            HoldAction.Settle("f1", setOf("f1")),
            snapshot,
            StatusViewScope.Mine,
        )
        val h1Ack = h1.acknowledge(t1, snapshot, workspace)
        assertEquals(listOf("f1", "s1"), h1Ack.apply(snapshot, workspace)!!.statusView!!.mine.settled.map { it.id })

        // 2. User immediately taps Undo before rev 2 (from Settle) arrives!
        val (h2, t2) = h1Ack.add(
            workspace,
            HoldAction.MoveToFocus("f1", setOf("f1")),
            snapshot,
            StatusViewScope.Mine,
        )
        // Base snapshot still has f1 in Focus, but hold stays until MoveToFocus is confirmed or fails.
        assertEquals(listOf("f1", "f2"), h2.apply(snapshot, workspace)!!.statusView!!.mine.focus.map { it.id })

        // 3. Intermediate rev 2 arrives with f1 in Settled (from earlier Settle write).
        // Hold MUST stay active so f1 stays in Focus instead of flashing to Settled!
        val rev2 = snapshot.copy(
            revision = 2L,
            statusView = snapshot.statusView!!.copy(
                mine = snapshot.statusView.mine.copy(
                    focus = listOf(row("f2", StatusTier.Focus)),
                    settled = listOf(row("f1", StatusTier.Settled), row("s1", StatusTier.Settled)),
                ),
            ),
        )
        val afterRev2 = h2.reconcile(rev2, workspace)
        assertFalse(afterRev2.isEmpty)
        assertEquals(listOf("f1", "f2"), afterRev2.apply(rev2, workspace)!!.statusView!!.mine.focus.map { it.id })

        // 4. Rev 3 arrives with f1 back in Focus -> acknowledged hold releases.
        val afterAck = afterRev2.acknowledge(t2, rev2, workspace)
        val rev3 = rev2.copy(revision = 3L, statusView = snapshot.statusView)
        assertTrue(afterAck.reconcile(rev3, workspace).isEmpty)
    }

    @Test fun followingChildMovesWithItsParentAndReturnsToItFromSettled() {
        val child = row("child", StatusTier.Focus).copy(followsParent = true)
        val done = row("done", StatusTier.Settled).copy(followsParent = true, placeholderParentId = "parent")
        val base = baseSnapshot(
            layout = StatusViewLayout(
                pinned = listOf(StatusViewPinGroup("work", "Work", emptyList())),
                focus = listOf(row("woke", StatusTier.Focus, woken = true), row("parent", StatusTier.Focus, children = listOf(child)), row("other", StatusTier.Focus)),
                settled = listOf(done),
            ),
            sessions = listOf(session("woke"), session("parent"), session("child", openedBySessionId = "parent"),
                session("done", openedBySessionId = "parent", settledAt = 5L), session("other")),
        )
        fun held(command: StatusViewCommand, on: CatalogSnapshot) =
            HomeOptimisticHolds().add(workspace, HoldAction.fromCommand(command)!!, on, StatusViewScope.Mine).first
        fun apply(command: StatusViewCommand, on: CatalogSnapshot) = held(command, on).apply(on, workspace)!!

        // Moving the parent to a section keeps the child under it: the reported bug.
        val sectioned = apply(StatusViewCommand.Move("parent", StatusViewTarget.Pinned("work"), null), base)
        val pinned = sectioned.statusView!!.mine.pinned.single().rows.single()
        assertEquals("parent" to listOf("child"), pinned.id to pinned.children.map { it.id })
        assertEquals(StatusTier.Pinned to true, pinned.children.single().let { it.tier to it.followsParent })
        assertEquals(listOf("woke", "other"), sectioned.statusView!!.mine.focus.map { it.id })

        val later = apply(StatusViewCommand.Snooze("parent", 90_000L, false), sectioned)
        val asleep = later.statusView!!.mine.later.single()
        assertEquals("parent" to listOf("child"), asleep.id to asleep.children.map { it.id })
        assertEquals(90_000L, asleep.children.single().snoozedUntil)

        // A settled parent leaves its open child at the top of Focus (woken rows no longer float).
        for (source in listOf(base, sectioned, later)) {
            val focus = apply(StatusViewCommand.Settle("parent", false), source).statusView!!.mine.focus
            assertEquals(listOf("child", "woke", "other"), focus.map { it.id })
            assertFalse(focus[0].followsParent)
        }

        // The child settles on its own out of a pinned family.
        val settledChild = apply(StatusViewCommand.Settle("child", false), sectioned)
        assertEquals("parent", settledChild.statusView!!.mine.settled.first().also { assertEquals("child", it.id) }.placeholderParentId)
        assertTrue(settledChild.statusView!!.mine.pinned.single().rows.single().children.isEmpty())

        // A restored settled child returns to its parent, wherever that is.
        for (source in listOf(base, sectioned, later)) {
            val restore = held(StatusViewCommand.MoveToFocus("done", false), source)
            val restored = restore.apply(source, workspace)!!
            val layout = restored.statusView!!.mine
            val parent = (layout.pinned.flatMap { it.rows } + layout.focus + layout.later).single { it.id == "parent" }
            assertEquals(listOf("child", "done"), parent.children.map { it.id })
            assertTrue(layout.settled.isEmpty())
            assertTrue(restore.reconcile(restored.copy(revision = 9L), workspace).isEmpty)
            assertFalse(restore.reconcile(source.copy(revision = 9L), workspace).isEmpty)
        }
    }

    @Test fun moveHoldCarriesOpenerChildrenAndReleasesOnLandingOrTwoMissesAfterAck() {
        val snapshot = baseSnapshot(
            layout = StatusViewLayout(
                focus = listOf(
                    row("f1", StatusTier.Focus),
                    row("f2", StatusTier.Focus, children = listOf(row("kid", StatusTier.Focus))),
                ),
            ),
            sessions = listOf(session("f1"), session("f2"), session("kid", openedBySessionId = "f2")),
        )
        val cmd = StatusViewCommand.Move("f2", StatusViewTarget.Focus, "f1")
        val (holds, token) = HomeOptimisticHolds().add(
            workspace,
            HoldAction.Move(cmd),
            snapshot,
            StatusViewScope.Mine,
        )
        val applied = holds.apply(snapshot, workspace)!!
        assertEquals(listOf("f2", "f1"), applied.statusView!!.mine.focus.map { it.id })
        assertEquals(listOf("kid"), applied.statusView.mine.focus.first().children.map { it.id })

        // Before acknowledgement, unrelated updates keep the hold.
        val miss1 = snapshot.copy(revision = 2L)
        val acked = holds.acknowledge(token, miss1, workspace)
        assertFalse(acked.isEmpty)

        // When a catalog confirms the landed placement, the hold releases immediately.
        val landedSnapshot = applied.copy(revision = 3L)
        assertTrue(acked.reconcile(landedSnapshot, workspace).isEmpty)
        assertTrue(holds.reconcile(landedSnapshot, workspace).isEmpty)

        // Two catalog updates after acknowledgement without landing release the hold.
        val miss2 = snapshot.copy(revision = 3L)
        val afterOneMiss = acked.reconcile(miss2, workspace)
        assertFalse(afterOneMiss.isEmpty)
        val miss3 = snapshot.copy(revision = 4L)
        assertTrue(afterOneMiss.reconcile(miss3, workspace).isEmpty)
    }

    @Test fun holdsDoNotLeakAcrossWorkspacesAndFeedAllHomeGroupings() {
        val snapshot = baseSnapshot()
        val (holds, _) = HomeOptimisticHolds().add(
            workspace,
            HoldAction.Settle("f1", setOf("f1")),
            snapshot,
            StatusViewScope.Mine,
        )
        // Other workspace ignores this hold.
        assertEquals(snapshot, holds.apply(snapshot, workspaceHoldKey("u1", "w2")))

        // Applied snapshot updates Status, Time, and Project groupings consistently.
        val held = holds.apply(snapshot, workspace)!!
        val statusSections = ChatListModel.home(held, HomeGrouping.Status, owner = "u1", today = LocalDate.parse("2026-11-01"), zone = ZoneOffset.UTC)
        assertEquals(listOf("f2"), statusSections.first { it.id == "status-focus" }.chats.map { it.id })
        assertEquals(listOf("f1", "s1"), statusSections.first { it.id == "status-settled" }.chats.map { it.id })

        val timeSections = ChatListModel.home(held, HomeGrouping.Time, owner = "u1", today = LocalDate.parse("2026-11-01"), zone = ZoneOffset.UTC)
        assertEquals(listOf("f1", "s1"), timeSections.first { it.id == "status-settled" }.chats.map { it.id })
        assertFalse(timeSections.filterNot { it.id == "status-settled" }.flatMap { it.chats }.any { it.id == "f1" })

        val projectSections = ChatListModel.home(held, HomeGrouping.Project, owner = "u1", today = LocalDate.parse("2026-11-01"), zone = ZoneOffset.UTC)
        assertEquals(listOf("f1", "s1"), projectSections.first { it.id == "status-settled" }.chats.map { it.id })
    }

    @Test fun controllerExpiresAcknowledgedHoldAfterFiveSeconds() = runTest {
        val snapshot = baseSnapshot()
        val controller = HomeOptimisticHoldController(this, workspace, snapshot)
        val gate = CompletableDeferred<Int>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            controller.runStatus(StatusViewScope.Mine, StatusViewCommand.Settle("f1", includeOpened = false)) { gate.await() }
        }

        // In-flight hold applies immediately before the write completes.
        assertFalse(controller.state.isEmpty)
        assertEquals(listOf("f1", "s1"), controller.apply(snapshot, workspace)!!.statusView!!.mine.settled.map { it.id })

        gate.complete(1)
        runCurrent()
        job.join()
        assertFalse(controller.state.isEmpty)

        // Remains held up to 4,999 ms, then expires cleanly at 5,000 ms.
        advanceTimeBy(HomeOptimisticHolds.HOLD_TIMEOUT_MS - 1)
        runCurrent()
        assertFalse(controller.state.isEmpty)

        advanceTimeBy(1)
        runCurrent()
        assertTrue(controller.state.isEmpty)
        assertEquals(snapshot, controller.apply(snapshot, workspace))
    }

    @Test fun controllerCancelsTimerOnEarlyConfirmAndSupersession() = runTest {
        val snapshot = baseSnapshot()
        val controller = HomeOptimisticHoldController(this, workspace, snapshot)
        controller.runStatus(StatusViewScope.Mine, StatusViewCommand.Settle("f1", includeOpened = false)) { 1 }
        assertFalse(controller.state.isEmpty)
        assertEquals(1, coroutineContext[Job]!!.children.count { it.isActive })

        // Early confirmation cancels the 5 s timer immediately.
        val confirmed = controller.apply(snapshot, workspace)!!.copy(revision = 2L)
        controller.reconcile(workspace, confirmed)
        assertTrue(controller.state.isEmpty)
        assertEquals(0, coroutineContext[Job]!!.children.count { it.isActive })

        // Superseding an acknowledged hold cancels the superseded token's timer.
        controller.reconcile(workspace, snapshot)
        controller.runStatus(StatusViewScope.Mine, StatusViewCommand.Settle("f1", includeOpened = false)) { 1 }
        assertEquals(1, coroutineContext[Job]!!.children.count { it.isActive })
        val gate = CompletableDeferred<Int>()
        val supersedingJob = launch(start = CoroutineStart.UNDISPATCHED) {
            controller.runStatus(StatusViewScope.Mine, StatusViewCommand.Snooze("f1", until = 50_000L, includeOpened = false)) { gate.await() }
        }
        assertEquals(0, coroutineContext[Job]!!.children.count { it.isActive && it !== supersedingJob })
        val snoozedSnapshot = controller.apply(snapshot, workspace)!!.copy(revision = 3L)
        gate.complete(1)
        runCurrent()
        supersedingJob.join()
        assertEquals(1, coroutineContext[Job]!!.children.count { it.isActive })

        // Confirming the superseding hold leaves zero active timers.
        controller.reconcile(workspace, snoozedSnapshot)
        assertTrue(controller.state.isEmpty)
        assertEquals(0, coroutineContext[Job]!!.children.count { it.isActive })
    }

    @Test fun controllerCancelsTimersOnWorkspaceSwitchAndGuardsEmptyWorkspace() = runTest {
        val snapshot = baseSnapshot()
        val controller = HomeOptimisticHoldController(this, workspace, snapshot)
        controller.runStatus(StatusViewScope.Mine, StatusViewCommand.Settle("f1", includeOpened = false)) { 1 }
        assertFalse(controller.state.isEmpty)
        assertEquals(1, coroutineContext[Job]!!.children.count { it.isActive })

        // Switching workspaces drops holds and cancels timers even with a null snapshot.
        controller.reconcile(workspaceHoldKey("u1", "w2"), null)
        assertTrue(controller.state.isEmpty)
        assertEquals(0, coroutineContext[Job]!!.children.count { it.isActive })

        // Empty workspace key (signed-out) never adds a hold.
        controller.reconcile("", null)
        assertEquals(1, controller.runStatus(StatusViewScope.Team, StatusViewCommand.Settle("f1", includeOpened = false)) { 1 })
        assertTrue(controller.runArchive("f1", archived = true, snapshot.sessions) {})
        assertTrue(controller.state.isEmpty)
    }

    @Test fun controllerRollsBackOnCancellationAndZeroWritesRefusal() = runTest {
        val snapshot = baseSnapshot()
        val controller = HomeOptimisticHoldController(this, workspace, snapshot)

        // CancellationException rolls back immediately and rethrows.
        val cancelGate = CompletableDeferred<Int>()
        var rethrewCancellation = false
        val cancelJob = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                controller.runStatus(StatusViewScope.Mine, StatusViewCommand.Settle("f1", includeOpened = false)) { cancelGate.await() }
            } catch (cancelled: CancellationException) {
                rethrewCancellation = true
                throw cancelled
            }
        }
        assertFalse(controller.state.isEmpty)
        cancelJob.cancel()
        runCurrent()
        assertTrue(rethrewCancellation)
        assertTrue(controller.state.isEmpty)
        assertEquals(snapshot, controller.apply(snapshot, workspace))

        // Zero-writes refusal rolls back immediately.
        val refusalGate = CompletableDeferred<Int>()
        var writes = -1
        val refusalJob = launch(start = CoroutineStart.UNDISPATCHED) {
            writes = controller.runStatus(StatusViewScope.Mine, StatusViewCommand.Settle("f1", includeOpened = false)) { refusalGate.await() }
        }
        assertFalse(controller.state.isEmpty)
        refusalGate.complete(0)
        runCurrent()
        refusalJob.join()
        assertEquals(0, writes)
        assertTrue(controller.state.isEmpty)
        assertEquals(snapshot, controller.apply(snapshot, workspace))
    }

    @Test fun controllerRunStatusUndoCollapsesMovesAndTreatsZeroWritesAsSuccess() = runTest {
        val layout = StatusViewLayout(
            pinned = listOf(StatusViewPinGroup("sec1", "Release", listOf(row("pin2", StatusTier.Pinned)))),
            focus = listOf(row("f1", StatusTier.Focus)),
            settled = listOf(row("pin1", StatusTier.Settled)),
        )
        val snapshot = baseSnapshot(
            layout = layout,
            sessions = listOf(
                session("pin2", pinned = true, pinSectionId = "sec1"),
                session("f1"),
                session("pin1", pinned = false, settledAt = 900L),
            ),
        )
        val controller = HomeOptimisticHoldController(this, workspace, snapshot)
        val commands = listOf(
            StatusViewCommand.MoveToFocus("pin1", includeOpened = false),
            StatusViewCommand.Move("pin1", StatusViewTarget.Pinned("sec1"), beforeId = null),
            StatusViewCommand.Settle("f1", includeOpened = false),
        )
        val gate = CompletableDeferred<Int>()
        var undoOk = false
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            undoOk = controller.runStatusUndo(StatusViewScope.Mine, commands) { gate.await() }
        }

        // Collapsed [MoveToFocus, Move(Pinned)] places pin1 in Pinned and clears settledAt.
        val inFlight = controller.apply(snapshot, workspace)!!
        val pin1Session = inFlight.sessions.first { it.id == "pin1" }
        assertTrue(pin1Session.pinned)
        assertEquals("sec1", pin1Session.pinSectionId)
        assertNull(pin1Session.settledAt)
        assertEquals(listOf("pin2", "pin1"), inFlight.statusView!!.mine.pinned.single().rows.map { it.id })
        assertEquals(listOf("f1"), inFlight.statusView.mine.settled.map { it.id })

        // No-op 0 writes do NOT flash-revert the Undo hold.
        gate.complete(0)
        runCurrent()
        job.join()
        assertTrue(undoOk)
        assertFalse(controller.state.isEmpty)

        // Confirming releases all holds and clears timers.
        controller.reconcile(workspace, inFlight.copy(revision = 2L))
        assertTrue(controller.state.isEmpty)

        // Throwing on a later session rolls back the failed session while keeping the earlier one.
        controller.reconcile(workspace, snapshot)
        val failedUndo = controller.runStatusUndo(StatusViewScope.Mine, commands) { command ->
            if ((command as? StatusViewCommand.Settle)?.sessionId == "f1") error("network error") else 1
        }
        assertFalse(failedUndo)
        val partial = controller.apply(snapshot, workspace)!!
        assertEquals(listOf("pin2", "pin1"), partial.statusView!!.mine.pinned.single().rows.map { it.id })
        assertTrue(partial.statusView.mine.settled.any { it.id == "pin1" }.not())
        assertEquals(listOf("f1"), partial.statusView.mine.focus.map { it.id })
        controller.reconcile("", null)
    }

    @Test fun controllerRunArchiveHidesLifecycleFamiliesAndReleasesOnConfirmFailureOrTimeout() = runTest {
        val layout = StatusViewLayout(
            focus = listOf(
                row("p", StatusTier.Focus, children = listOf(row("child", StatusTier.Focus), row("unrelatedChild", StatusTier.Focus))),
                row("other", StatusTier.Focus),
            ),
        )
        val sessions = listOf(
            session("p"),
            session("child", openedBySessionId = "p"),
            session("grand", openedByRootSessionId = "p"),
            session("tab", parentSessionId = "p"),
            // A statusView.parents-only child outside archive lifecycle edges promotes cleanly rather than vanishing.
            session("unrelatedChild"),
            session("other"),
        )
        val snapshot = baseSnapshot(layout = layout, sessions = sessions)
        val controller = HomeOptimisticHoldController(this, workspace, snapshot)

        // Failed archive write rolls back immediately.
        assertFalse(controller.runArchive("p", archived = true, sessions) { error("offline") })
        assertTrue(controller.state.isEmpty)

        // In-flight archive hides p and all lifecycle edges while promoting unrelatedChild.
        val gate = CompletableDeferred<Unit>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            controller.runArchive("p", archived = true, sessions) { gate.await() }
        }
        val applied = controller.apply(snapshot, workspace)!!
        assertTrue(applied.sessions.first { it.id == "p" }.archived)
        assertTrue(applied.sessions.first { it.id == "child" }.archived)
        assertTrue(applied.sessions.first { it.id == "grand" }.archived)
        assertTrue(applied.sessions.first { it.id == "tab" }.archived)
        assertFalse(applied.sessions.first { it.id == "unrelatedChild" }.archived)
        assertEquals(listOf("unrelatedChild", "other"), applied.statusView!!.mine.focus.map { it.id })

        gate.complete(Unit)
        runCurrent()
        job.join()
        assertFalse(controller.state.isEmpty)

        // Confirming catalog releases archive hold and cancels timer.
        val confirmedArchive = applied.copy(revision = 2L)
        controller.reconcile(workspace, confirmedArchive)
        assertTrue(controller.state.isEmpty)
        assertEquals(0, coroutineContext[Job]!!.children.count { it.isActive })

        // Unarchive removes from Archived view immediately and expires after 5 s if unconfirmed.
        assertTrue(controller.runArchive("p", archived = false, applied.sessions) {})
        val unarchivedApplied = controller.apply(confirmedArchive, workspace)!!
        assertTrue(ChatListModel.home(unarchivedApplied, HomeGrouping.Time, archived = true).isEmpty())
        advanceTimeBy(HomeOptimisticHolds.HOLD_TIMEOUT_MS)
        runCurrent()
        assertTrue(controller.state.isEmpty)
    }

    @Test fun confirmedSnapshotExcludesOptimisticArchiveFromBatchDeletion() = runTest {
        val snapshot = baseSnapshot(sessions = listOf(session("s1"), session("s2", archived = true)))
        val controller = HomeOptimisticHoldController(this, workspace, snapshot)
        val gate = CompletableDeferred<Unit>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            controller.runArchive("s1", archived = true, snapshot.sessions) { gate.await() }
        }
        val effective = controller.apply(snapshot, workspace)!!
        assertTrue(effective.sessions.first { it.id == "s1" }.archived)
        assertNull(archiveTargets(controller.confirmedSnapshot?.sessions.orEmpty(), "s1"))
        assertEquals(setOf("s2"), archiveTargets(controller.confirmedSnapshot?.sessions.orEmpty(), "s2"))

        gate.complete(Unit)
        runCurrent()
        job.join()
        assertNull(archiveTargets(controller.confirmedSnapshot?.sessions.orEmpty(), "s1"))

        controller.reconcile(workspace, effective.copy(revision = 2L))
        assertEquals(setOf("s1"), archiveTargets(controller.confirmedSnapshot?.sessions.orEmpty(), "s1"))
    }

    @Test fun moveToNamedSectionClearsLaterSnoozeForSubsequentSettleUndo() {
        val snapshot = baseSnapshot(
            layout = StatusViewLayout(
                pinned = listOf(StatusViewPinGroup("sec1", "Release", emptyList())),
                later = listOf(row("l1", StatusTier.Later, snoozedUntil = 80_000L)),
            ),
            sessions = listOf(session("l1", snoozedUntil = 80_000L)),
        )
        val (holds, _) = HomeOptimisticHolds().add(
            workspace,
            HoldAction.Move(StatusViewCommand.Move("l1", StatusViewTarget.Pinned("sec1"), beforeId = null)),
            snapshot,
            StatusViewScope.Team,
            nowMs = 1_000L,
        )
        val pinnedSnapshot = holds.apply(snapshot, workspace)!!
        val moved = pinnedSnapshot.sessions.first { it.id == "l1" }
        assertTrue(moved.pinned)
        assertEquals("sec1", moved.pinSectionId)
        assertNull(moved.snoozedUntil)
        val undoCommands = ChatListModel.restore(pinnedSnapshot.sessions, listOf("l1"), StatusTier.Pinned, now = 2_000L, pins = ChatListModel.pinPlaces(pinnedSnapshot.statusView!!.team))
        assertEquals(StatusViewCommand.Move("l1", StatusViewTarget.Pinned("sec1"), null), undoCommands.last())
        assertFalse(undoCommands.any { it is StatusViewCommand.Snooze })
    }
}
