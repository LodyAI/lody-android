package app.lody.android.home

import android.app.Application
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import app.lody.android.auth.WorkspaceMember
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.CatalogProject
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.StatusTier
import app.lody.android.runtime.StatusView
import app.lody.android.runtime.StatusViewLayout
import app.lody.android.runtime.StatusViewPinGroup
import app.lody.android.runtime.StatusViewRow
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class HomeFilterTest {

    @get:Rule
    val compose = createComposeRule()

    @Test fun listShowsLatestSyncInEachWindowAndReplacesOldWorkspaceImmediately() {
        fun snapshot(title: String) = CatalogSnapshot(
            revision = 1, projects = emptyList(), machineIds = emptyList(),
            sessions = listOf(session("chat", "machine").copy(title = title)),
        )
        val incoming = androidx.compose.runtime.mutableStateOf(snapshot("first"))
        val workspace = androidx.compose.runtime.mutableStateOf("one")
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val displayed = androidx.compose.runtime.key(workspace.value) { rememberListSnapshot(incoming.value) }
            androidx.compose.foundation.text.BasicText(displayed.sessions.single().title)
        }
        compose.mainClock.advanceTimeBy(32)
        compose.runOnIdle { incoming.value = snapshot("intermediate") }
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(80)
        compose.runOnIdle { incoming.value = snapshot("latest") }
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(80)
        compose.onNodeWithText("first").assertIsDisplayed()
        compose.mainClock.advanceTimeBy(128)
        compose.onNodeWithText("latest").assertIsDisplayed()
        compose.runOnIdle {
            incoming.value = snapshot("other")
            workspace.value = "two"
        }
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(64)
        compose.onNodeWithText("other").assertIsDisplayed()
    }

    private val today = LocalDate.of(2026, 12, 18)
    private val zone = ZoneOffset.UTC
    private val nowMs = today.atStartOfDay(zone).toInstant().toEpochMilli() + 3_600_000L

    private fun session(
        id: String,
        machineId: String,
        projectId: String = "proj-a",
        userId: String? = "u-me",
        status: String = "idle",
        pinned: Boolean = false,
        archived: Boolean = false,
        parentSessionId: String? = null,
        openedBySessionId: String? = null,
        lastMessageAt: Long? = nowMs,
        lastReadAt: Long? = nowMs,
    ) = CatalogSession(
        id = id,
        machineId = machineId,
        projectId = projectId,
        title = "Title $id",
        status = status,
        archived = archived,
        pinned = pinned,
        createdAt = "2026-12-18T00:30:00Z",
        lastMessageAt = lastMessageAt,
        lastReadAt = lastReadAt,
        userId = userId,
        parentSessionId = parentSessionId,
        openedBySessionId = openedBySessionId,
    )

    private fun statusRow(
        id: String,
        tier: StatusTier = StatusTier.Focus,
        children: List<StatusViewRow> = emptyList(),
        activityAt: Long = nowMs,
        unread: Boolean = false,
    ) = StatusViewRow(
        id = id,
        tier = tier,
        children = children,
        activityAt = activityAt,
        unread = unread,
        snoozedUntil = null,
        woken = false,
        idle = false,
        canManage = true,
        canPrefer = true,
    )

    @Test
    fun machineCandidatesOrderOnlineFirstAndOmitZeroSessionOffline() {
        val snapshot = CatalogSnapshot(
            revision = 1,
            projects = emptyList(),
            machineIds = listOf("m-zero-offline", "m-offline-one", "m-online-b", "m-online-a", "m-online-zero"),
            machineNames = mapOf(
                "m-zero-offline" to "Old Mini",
                "m-offline-one" to "MacBook Pro",
                "m-online-b" to "dev-linux",
                "m-online-a" to "Alpha Mac",
                "m-online-zero" to "Cloud Runner",
            ),
            machineOs = mapOf(
                "m-online-a" to "darwin",
                "m-online-b" to "linux",
            ),
            sessions = listOf(
                session("s1", "m-online-b"),
                session("s2", "m-online-b"),
                session("s3", "m-offline-one"),
                // Internal Tab should not inflate machine session count.
                session("t1", "m-zero-offline", parentSessionId = "s3"),
                // Archived chat should not count in open-chats mode.
                session("a1", "m-zero-offline", archived = true),
            ),
        )

        val candidates = HomeFilterModel.machineCandidates(
            snapshot = snapshot,
            onlineMachineIds = setOf("m-online-b", "m-online-a", "m-online-zero"),
            archived = false,
        )

        assertEquals(
            listOf("m-online-a", "m-online-zero", "m-online-b", "m-offline-one"),
            candidates.map { it.id },
        )
        assertEquals(listOf(true, true, true, false), candidates.map { it.online })
        assertEquals(listOf(0, 0, 2, 1), candidates.map { it.sessionCount })
        assertFalse(candidates.any { it.id == "m-zero-offline" })

        // In archived mode, m-zero-offline has 1 archived chat so it appears under offline.
        val archivedCandidates = HomeFilterModel.machineCandidates(
            snapshot = snapshot,
            onlineMachineIds = setOf("m-online-a"),
            archived = true,
        )
        assertTrue(archivedCandidates.any { it.id == "m-zero-offline" && it.online == false && it.sessionCount == 1 })
    }

    @Test
    fun machineFilterHiddenAndInactiveWhenOneOrFewerCandidates() {
        val single = listOf(HomeMachineCandidate("m1", "Mac Studio", online = true, sessionCount = 3))
        assertEquals(emptySet<String>(), HomeFilterModel.effectiveMachineFilter(setOf("m1"), single))

        val two = single + HomeMachineCandidate("m2", "Linux Box", online = false, sessionCount = 1)
        assertEquals(setOf("m1"), HomeFilterModel.effectiveMachineFilter(setOf("m1", "removed"), two))
    }

    @Test
    fun persistedMachineFilterAutoPrunesRemovedMachines() {
        val snapshot = CatalogSnapshot(
            revision = 2,
            projects = emptyList(),
            machineIds = listOf("m-online", "m-offline-empty", "m-offline-active"),
            sessions = listOf(session("s1", "m-offline-active")),
        )

        // Before snapshot loads: never wipe saved selection.
        assertEquals(
            setOf("m-online", "m-removed"),
            HomeFilterModel.prunePersistedMachines(setOf("m-online", "m-removed"), snapshot = null, onlineMachineIds = null),
        )

        // Cached snapshot without live presence: prune only absent machines, keep catalog machines.
        assertEquals(
            setOf("m-online", "m-offline-empty"),
            HomeFilterModel.prunePersistedMachines(
                setOf("m-online", "m-offline-empty", "m-removed"),
                snapshot = snapshot,
                onlineMachineIds = null,
            ),
        )

        // Live presence arrived: prune both removed and zero-session offline machines.
        assertEquals(
            setOf("m-online", "m-offline-active"),
            HomeFilterModel.prunePersistedMachines(
                setOf("m-online", "m-offline-empty", "m-offline-active", "m-removed"),
                snapshot = snapshot,
                onlineMachineIds = setOf("m-online"),
            ),
        )
    }

    @Test
    fun machineFilterPersistsPerWorkspace() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        HomeMachineFilters.save(context, "ws-1", setOf("m1", "m2"))
        HomeMachineFilters.save(context, "ws-2", setOf("m3"))

        assertEquals(setOf("m1", "m2"), HomeMachineFilters.load(context, "ws-1"))
        assertEquals(setOf("m3"), HomeMachineFilters.load(context, "ws-2"))
        assertEquals(emptySet<String>(), HomeMachineFilters.load(context, "ws-3"))

        HomeMachineFilters.save(context, "ws-1", emptySet())
        assertEquals(emptySet<String>(), HomeMachineFilters.load(context, "ws-1"))
        assertEquals(setOf("m3"), HomeMachineFilters.load(context, "ws-2"))
    }

    @Test
    fun ownerCandidatesPlaceCurrentUserFirstThenByActivityCount() {
        val snapshot = CatalogSnapshot(
            revision = 1,
            projects = emptyList(),
            machineIds = listOf("m1"),
            sessions = listOf(
                session("s1", "m1", userId = "u-b"),
                session("s2", "m1", userId = "u-b"),
                session("s3", "m1", userId = "u-a"),
            ),
        )
        val members = mapOf(
            "u-a" to WorkspaceMember("u-a", "Alice"),
            "u-b" to WorkspaceMember("u-b", "Bob"),
            "u-c" to WorkspaceMember("u-c", "Charlie"),
            "u-me" to WorkspaceMember("u-me", "Zixuan"),
        )

        val candidates = HomeFilterModel.ownerCandidates(snapshot, members, currentUserId = "u-me")
        assertEquals(listOf("u-me", "u-b", "u-a", "u-c"), candidates.map { it.id })
        assertEquals(listOf(true, false, false, false), candidates.map { it.isMe })
        assertEquals(listOf(0, 2, 1, 0), candidates.map { it.sessionCount })
        assertEquals(setOf("u-a"), HomeFilterModel.pruneOwners(setOf("u-a", "u-gone"), candidates))
    }

    @Test
    fun filtersApplyOrthogonallyAcrossStatusProjectTimeAndPinnedHiddenCount() {
        val sessions = listOf(
            session("pin-keep", "m1", "p1", userId = "u-a", pinned = true),
            session("pin-drop-machine", "m2", "p1", userId = "u-a", pinned = true),
            session("pin-drop-owner", "m1", "p1", userId = "u-b", pinned = true),
            session("focus-keep", "m1", "p1", userId = "u-a"),
            session("focus-drop-machine", "m2", "p2", userId = "u-a"),
            session("focus-drop-owner", "m1", "p2", userId = "u-b"),
            session("settled-keep", "m1", "p2", userId = "u-a"),
            session("settled-drop", "m2", "p2", userId = "u-b"),
            session("arch-keep", "m1", "p1", userId = "u-a", archived = true),
            session("arch-drop", "m2", "p1", userId = "u-a", archived = true),
        )
        val teamLayout = StatusViewLayout(
            pinned = listOf(
                StatusViewPinGroup(
                    sectionId = null,
                    name = null,
                    rows = listOf(
                        statusRow("pin-keep", StatusTier.Pinned),
                        statusRow("pin-drop-machine", StatusTier.Pinned),
                        statusRow("pin-drop-owner", StatusTier.Pinned),
                    ),
                    hiddenCount = 0,
                ),
            ),
            focus = listOf(
                statusRow("focus-keep", StatusTier.Focus),
                statusRow("focus-drop-machine", StatusTier.Focus),
                statusRow("focus-drop-owner", StatusTier.Focus),
            ),
            later = emptyList(),
            settled = listOf(
                statusRow("settled-keep", StatusTier.Settled),
                statusRow("settled-drop", StatusTier.Settled),
            ),
            nextChangeAt = null,
            canManageSections = true,
        )
        val snapshot = CatalogSnapshot(
            revision = 1,
            projects = listOf(
                CatalogProject("p1", "m1", "Alpha", "/a"),
                CatalogProject("p2", "m2", "Beta", "/b"),
            ),
            machineIds = listOf("m1", "m2"),
            sessions = sessions,
            statusView = StatusView(mine = teamLayout, team = teamLayout, parents = emptyMap(), nowMs = nowMs, sectionsLoaded = true),
        )

        // 1. Status grouping
        val statusSections = ChatListModel.home(
            snapshot, HomeGrouping.Status, owner = "u-me", today = today, zone = zone,
            machineIds = setOf("m1"), ownerIds = setOf("u-a"),
        )
        val statusPinned = statusSections.first { it.id == ChatListModel.PINNED_ID }
        assertEquals(listOf("pin-keep"), statusPinned.chats.map { it.id })
        assertEquals(2, statusPinned.hiddenCount)
        val statusFocus = statusSections.first { it.id == ChatListModel.tierKey(StatusTier.Focus) }
        assertEquals(listOf("focus-keep"), statusFocus.chats.map { it.id })
        val statusSettled = statusSections.first { it.id == ChatListModel.tierKey(StatusTier.Settled) }
        assertEquals(listOf("settled-keep"), statusSettled.chats.map { it.id })

        // 2. Project grouping (hidden pinned chats must NOT leak into project buckets)
        val projectSections = ChatListModel.home(
            snapshot, HomeGrouping.Project, owner = "u-me", today = today, zone = zone,
            machineIds = setOf("m1"), ownerIds = setOf("u-a"),
        )
        val projectPinned = projectSections.first { it.id == ChatListModel.PINNED_ID }
        assertEquals(listOf("pin-keep"), projectPinned.chats.map { it.id })
        assertEquals(2, projectPinned.hiddenCount)
        val projectBucket = projectSections.first { it.id == "project-p1" }
        assertEquals(listOf("focus-keep"), projectBucket.chats.map { it.id })
        assertFalse(projectSections.any { it.id == "project-p2" })

        // 3. Time grouping
        val timeSections = ChatListModel.home(
            snapshot, HomeGrouping.Time, owner = "u-me", today = today, zone = zone,
            machineIds = setOf("m1"), ownerIds = setOf("u-a"),
        )
        val timePinned = timeSections.first { it.id == ChatListModel.PINNED_ID }
        assertEquals(2, timePinned.hiddenCount)
        val todayBucket = timeSections.first { it.id == "bucket-Today" }
        assertEquals(listOf("focus-keep"), todayBucket.chats.map { it.id })

        // 4. Archived view
        val archivedSections = ChatListModel.home(
            snapshot, HomeGrouping.Status, owner = "u-me", today = today, zone = zone,
            archived = true, machineIds = setOf("m1"), ownerIds = setOf("u-a"),
        )
        assertEquals(listOf("arch-keep"), archivedSections.flatMap { it.chats }.map { it.id })
    }

    @Test
    fun crossMachineParentChildSessionsFilterPerSessionAndPromoteMatchingChildren() {
        val sessions = listOf(
            // Family 1: parent on m1, child-same on m1, child-other on m2
            session("p1", "m1", userId = "u-a"),
            session("c1-same", "m1", userId = "u-a", openedBySessionId = "p1"),
            session("c1-other", "m2", userId = "u-a", openedBySessionId = "p1"),
            // Family 2: parent on m2 (filtered out), child on m1 (must promote!)
            session("p2", "m2", userId = "u-a"),
            session("c2-promoted", "m1", userId = "u-a", openedBySessionId = "p2"),
            // Internal Tab on m1 for c2-promoted: waiting status must survive filter!
            session("c2-tab", "m1", userId = "u-b", status = "waiting", parentSessionId = "c2-promoted"),
        )
        val parents = mapOf("c1-same" to "p1", "c1-other" to "p1", "c2-promoted" to "p2")
        val layout = StatusViewLayout(
            pinned = emptyList(),
            focus = listOf(
                statusRow("p1", StatusTier.Focus, children = listOf(statusRow("c1-same"), statusRow("c1-other"))),
                statusRow("p2", StatusTier.Focus, children = listOf(statusRow("c2-promoted"))),
            ),
            later = emptyList(),
            settled = emptyList(),
            nextChangeAt = null,
            canManageSections = true,
        )
        val snapshot = CatalogSnapshot(
            revision = 1,
            projects = listOf(CatalogProject("proj-a", "m1", "Alpha", "/a")),
            machineIds = listOf("m1", "m2"),
            sessions = sessions,
            statusView = StatusView(mine = layout, team = layout, parents = parents, nowMs = nowMs, sectionsLoaded = true),
        )

        // Status grouping with machineIds = {m1} and ownerIds = {u-a}
        val statusFocus = ChatListModel.home(
            snapshot, HomeGrouping.Status, today = today, zone = zone,
            machineIds = setOf("m1"), ownerIds = setOf("u-a"),
        ).first { it.id == ChatListModel.tierKey(StatusTier.Focus) }.chats

        assertEquals(listOf("p1", "c1-same", "c2-promoted"), statusFocus.map { it.id })
        assertTrue(statusFocus[0].treeParent)
        assertEquals(1, statusFocus[0].childCount)
        assertEquals("p1", statusFocus[1].nestedUnder)
        assertTrue(statusFocus[1].firstChild)
        assertTrue(statusFocus[1].lastChild)
        // c2-promoted promotes cleanly to top-level root and keeps its internal Tab's Waiting attention!
        assertNull(statusFocus[2].nestedUnder)
        assertFalse(statusFocus[2].treeParent)
        assertEquals(ChatAttention.Waiting, statusFocus[2].attention)

        // Time grouping also promotes c2-promoted and preserves Tab attention.
        val timeRows = ChatListModel.home(
            snapshot, HomeGrouping.Time, today = today, zone = zone,
            machineIds = setOf("m1"), ownerIds = setOf("u-a"),
        ).flatMap { it.chats }

        assertEquals(setOf("p1", "c1-same", "c2-promoted"), timeRows.map { it.id }.toSet())
        val promotedTime = timeRows.first { it.id == "c2-promoted" }
        assertNull(promotedTime.nestedUnder)
        assertEquals(ChatAttention.Waiting, promotedTime.attention)
    }

    @Test
    fun allPinnedRowsHiddenStillKeepsPinnedSectionWithHiddenCount() {
        val snapshot = CatalogSnapshot(
            revision = 1,
            projects = emptyList(),
            machineIds = listOf("m1", "m2"),
            sessions = listOf(
                session("pin-1", "m2", userId = "u-a", pinned = true),
                session("pin-2", "m2", userId = "u-a", pinned = true),
                session("focus-1", "m1", userId = "u-a"),
            ),
            statusView = StatusView(
                mine = StatusViewLayout(
                    pinned = listOf(
                        StatusViewPinGroup(null, null, listOf(statusRow("pin-1", StatusTier.Pinned), statusRow("pin-2", StatusTier.Pinned)), hiddenCount = 1),
                    ),
                    focus = listOf(statusRow("focus-1")),
                    later = emptyList(),
                    settled = emptyList(),
                    nextChangeAt = null,
                    canManageSections = true,
                ),
                team = StatusViewLayout(
                    pinned = listOf(
                        StatusViewPinGroup(null, null, listOf(statusRow("pin-1", StatusTier.Pinned), statusRow("pin-2", StatusTier.Pinned)), hiddenCount = 0),
                    ),
                    focus = listOf(statusRow("focus-1")),
                    later = emptyList(),
                    settled = emptyList(),
                    nextChangeAt = null,
                    canManageSections = true,
                ),
                parents = emptyMap(),
                nowMs = nowMs,
                sectionsLoaded = true,
            ),
        )

        // In My tasks + machine m1: 1 already hidden by scope + 2 hidden by machine filter = 3 hidden!
        val sections = ChatListModel.home(
            snapshot, HomeGrouping.Status, owner = "u-a", today = today, zone = zone,
            machineIds = setOf("m1"),
        )
        val pinned = sections.first { it.id == ChatListModel.PINNED_ID }
        assertTrue(pinned.chats.isEmpty())
        assertEquals(3, pinned.hiddenCount)
    }

    @Test
    fun activeFilterBarRemovesIndividualChipAndClearsAll() {
        val removedMachines = mutableListOf<String>()
        val removedOwners = mutableListOf<String>()
        var cleared = false

        compose.setContent {
            LodyTheme {
                HomeActiveFilterBar(
                    machines = listOf(HomeMachineCandidate("m-studio", "Mac Studio", online = true, sessionCount = 4)),
                    owners = listOf(HomeOwnerCandidate("u-maya", "Maya Lin", sessionCount = 2)),
                    pageColor = LodyTheme.colors.bgBase,
                    onTapMachines = {},
                    onTapOwners = {},
                    onRemoveMachine = { removedMachines += it },
                    onRemoveOwner = { removedOwners += it },
                    onClearAll = { cleared = true },
                )
            }
        }

        compose.onNodeWithText("Mac Studio").assertIsDisplayed()
        compose.onNodeWithText("Maya").assertIsDisplayed()
        compose.onNodeWithContentDescription("Remove Mac Studio").performClick()
        compose.onNodeWithContentDescription("Remove Maya Lin").performClick()
        compose.onNodeWithTag("home-filter-clear-all").performClick()

        assertEquals(listOf("m-studio"), removedMachines)
        assertEquals(listOf("u-maya"), removedOwners)
        assertTrue(cleared)
    }

    @Test
    fun machineFilterSheetSearchesOnlineAndOfflineAndTogglesSelection() {
        val toggled = mutableListOf<String>()
        val candidates = listOf(
            HomeMachineCandidate("m-studio", "Mac Studio", os = "darwin", online = true, sessionCount = 6),
            HomeMachineCandidate("m-gpu", "gpu-rig-02", os = "linux", online = false, sessionCount = 2),
        )

        compose.setContent {
            LodyTheme {
                HomeMachineFilterSheet(
                    candidates = candidates,
                    selected = setOf("m-studio"),
                    onToggle = { toggled += it },
                    onClear = {},
                    onDismiss = {},
                )
            }
        }

        compose.onNodeWithText("Online").assertIsDisplayed()
        compose.onNodeWithText("Offline").assertIsDisplayed()
        compose.onNodeWithText("Mac Studio").assertIsDisplayed()
        compose.onNodeWithText("gpu-rig-02").assertIsDisplayed()

        // Search filters down to offline machine and toggles it.
        compose.onNodeWithContentDescription("Search machines").performTextInput("gpu")
        compose.onAllNodesWithText("Mac Studio").assertCountEquals(0)
        compose.onNodeWithTag("home-machine-option:m-gpu").performClick()
        assertEquals(listOf("m-gpu"), toggled)
    }

    @Test
    fun homeScopeDefaultsToTeamPerWorkspaceAndShowsTeammateTaskInNewWorkspace() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        context.getSharedPreferences("home", android.content.Context.MODE_PRIVATE).edit().clear().commit()

        val wsA = HomeGroupings.scopeKey("u-me", "ws-a")
        val wsB = HomeGroupings.scopeKey("u-me", "ws-b")

        // Default for any unseen workspace is Team.
        assertEquals(HomeScope.Team, HomeGroupings.loadScope(context, wsA))
        assertEquals(HomeScope.Team, HomeGroupings.loadScope(context, wsB))

        // Choosing Mine in workspace A does not leak into newly joined workspace B.
        HomeGroupings.saveScope(context, wsA, HomeScope.Mine)
        assertEquals(HomeScope.Mine, HomeGroupings.loadScope(context, wsA))
        assertEquals(HomeScope.Team, HomeGroupings.loadScope(context, wsB))

        // In workspace B, a teammate's first task is visible by default (distinct mine vs team layouts).
        val teammateTask = session("s-team", "m1", userId = "u-alice")
        val statusView = StatusView(
            mine = StatusViewLayout(focus = emptyList(), later = emptyList(), settled = emptyList()),
            team = StatusViewLayout(focus = listOf(statusRow("s-team")), later = emptyList(), settled = emptyList()),
            nowMs = nowMs,
        )
        val snapshot = CatalogSnapshot(
            revision = 1,
            projects = listOf(CatalogProject("proj-a", "Project A", "m1", "/tmp/a")),
            machineIds = listOf("m1"),
            sessions = listOf(teammateTask),
            statusView = statusView,
        )

        val scopeB = HomeGroupings.loadScope(context, wsB)
        val ownerB = "u-me".takeIf { scopeB == HomeScope.Mine }
        val sectionsB = ChatListModel.home(snapshot, HomeGrouping.Status, owner = ownerB, today = today, zone = zone)
        assertEquals(listOf("s-team"), sectionsB.flatMap { it.chats }.map { it.id })

        // Returning to workspace A keeps its explicit Mine choice.
        val scopeA = HomeGroupings.loadScope(context, wsA)
        val ownerA = "u-me".takeIf { scopeA == HomeScope.Mine }
        val sectionsA = ChatListModel.home(snapshot, HomeGrouping.Status, owner = ownerA, today = today, zone = zone)
        assertTrue(sectionsA.flatMap { it.chats }.isEmpty())
    }
}
