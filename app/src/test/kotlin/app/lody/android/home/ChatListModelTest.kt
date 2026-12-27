package app.lody.android.home

import app.lody.android.auth.WorkspaceRole
import app.lody.android.runtime.CatalogJson
import app.lody.android.runtime.CatalogProject
import app.lody.android.runtime.CatalogPullRequest
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.StatusTier
import app.lody.android.runtime.StatusView
import app.lody.android.runtime.StatusViewLayout
import app.lody.android.runtime.StatusViewPinGroup
import app.lody.android.runtime.StatusViewRow
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class ChatListModelTest {
    @Test fun activityTracksCreatedDateAndLastMessageAcrossCatalogCopies() {
        val created = session("new", "p", at = "2026-01-01T01:00:00+01:00")
        assertEquals(Instant.parse("2026-01-01T00:00:00Z").toEpochMilli(), ChatListModel.activityAt(created))
        val sent = created.copy(lastMessageAt = 42L, createdAt = "invalid")
        assertEquals(42L, ChatListModel.activityAt(sent))
        assertNull(ChatListModel.activityAt(sent.copy(lastMessageAt = null)))
    }

    @Test fun archiveDeletionRechecksEachConversationAndKeepsIndependentFailures() = kotlinx.coroutines.runBlocking {
        fun archived(id: String) = session(id, "p", archived = true, at = "2026-01-01")
        var rows = listOf(archived("a"), archived("tab").copy(parentSessionId = "a"),
            archived("child").copy(openedBySessionId = "a"), archived("b"), archived("c"), archived("d"), archived("e"))
        val plan = listOf("a", "b", "c", "d", "e").associateWith { archiveTargets(rows, it)!! }
        assertEquals(setOf("a", "tab"), plan["a"])
        assertNull(archiveTargets(rows, "tab"))
        val failed = deleteArchives(plan, { rows }, allowed = { it != "e" }) { id, targets ->
            if (id == "a") {
                rows = rows.map { if (it.id == "b") it.copy(archived = false) else it } +
                    archived("new").copy(parentSessionId = "c")
                error("unconfirmed")
            }
            rows = rows.filterNot { it.id in targets }
        }
        assertEquals(setOf("a", "b", "c", "e"), failed)
        assertEquals(listOf("a", "tab", "child", "b", "c", "e", "new"), rows.map { it.id })
    }

    @Test fun permanentDeletionNeedsTheConversationOwnerOrAWorkspaceAdmin() {
        val rows = listOf(
            session("mine", "p", at = "").copy(userId = "me"),
            session("theirs", "p", at = "").copy(userId = "other"),
            session("unowned", "p", at = ""),
            session("my-tab", "p", at = "").copy(userId = "me", parentSessionId = "theirs"),
            session("their-tab", "p", at = "").copy(userId = "other", parentSessionId = "mine"),
            session("orphan-tab", "p", at = "").copy(userId = "me", parentSessionId = "gone"),
        )
        fun allowed(role: String?) = rows.map { it.id }.filterTo(mutableSetOf()) { canPermanentlyDelete(rows, it, "me", WorkspaceRole.parse(role)) }
        for (role in listOf("owner", "member, admin")) assertEquals(rows.map { it.id }.toSet(), allowed(role))
        for (role in listOf("member", null)) assertEquals(setOf("mine", "their-tab", "orphan-tab"), allowed(role))
        assertFalse(canPermanentlyDelete(rows, "unowned", null, WorkspaceRole.MEMBER))
    }

    @Test fun archiveSelectionDropsHiddenItemsAndInvalidatesConfirmation() {
        val selection = ArchiveSelection()
        selection.update(setOf("a", "b"))
        selection.start("a")
        selection.toggle("b")
        selection.confirmation = selection.selected.associateWith { setOf(it) }
        selection.update(setOf("b", "c"))
        assertNull(selection.confirmation)
        assertEquals(setOf("b"), selection.selected)
        selection.cancel()
        assertTrue(selection.selected.isEmpty())
        assertFalse(selection.active)
    }

    private fun session(id: String, project: String, status: String = "idle", archived: Boolean = false, pinned: Boolean = false, at: String) =
        CatalogSession(id, "m", project, "Chat $id", status, archived, pinned, at)

    @Test fun projectIndexAppearsDuringScrollAndLingersAfterScrollOrDirectTouch() {
        var index = ProjectIndexVisibility()
        assertFalse(index.shown)
        index = index.update(available = true, scrolling = true)
        assertTrue(index.shown)
        assertFalse(index.lingering)
        assertEquals(index, index.hide())
        index = index.update(available = true, scrolling = false)
        assertTrue(index.shown)
        assertTrue(index.lingering)
        index = index.update(available = true, touching = true)
        assertEquals(index, index.hide())
        // A jump may start and finish scrolling while the user still scrubs.
        index = index.update(available = true, scrolling = true)
            .update(available = true, scrolling = false)
        assertTrue(index.shown)
        assertFalse(index.lingering)
        index = index.update(available = true, touching = false)
        assertTrue(index.lingering)
        assertFalse(index.hide().shown)
    }

    @Test fun projectIndexDismissesOnBackgroundOrUnavailableListWithoutResurrection() {
        val held = ProjectIndexVisibility().update(available = true, scrolling = true, touching = true)
        val dismissed = held.update(available = false)
        assertEquals(ProjectIndexVisibility(), dismissed)
        assertFalse(dismissed.update(available = true, scrolling = false).shown)
        assertFalse(dismissed.hide().shown)
        assertTrue(dismissed.update(available = true, scrolling = true).shown)
    }

    @Test fun projectIndexDirectTouchSelectsTheIconUnderTheFinger() {
        for (pitch in listOf(48f, 96f)) {
            for (index in 0 until 40) {
                assertEquals(index, projectIndexScrubTarget(4f + (index + 0.5f) * pitch, 4f, pitch, 40))
            }
            // A down just either side of a cell boundary must tolerate finger jitter.
            val boundary = 4f + pitch
            for (side in listOf(-1f, 1f)) {
                val down = boundary + side * 0.5f
                val tapped = if (side < 0) 0 else 1
                for (movement in listOf(-8f, -1f, 0f, 1f, 8f)) {
                    assertEquals(tapped, projectIndexScrubTarget(down + movement, 4f, pitch, 40, down, 8f))
                }
                // Beyond slop, resume the existing absolute targeting in either direction.
                assertEquals(0, projectIndexScrubTarget(down - 9f, 4f, pitch, 40, down, 8f))
                assertEquals(1, projectIndexScrubTarget(down + 9f, 4f, pitch, 40, down, 8f))
            }
            assertEquals(0, projectIndexScrubTarget(-100f, 4f, pitch, 40))
            assertEquals(39, projectIndexScrubTarget(10000f, 4f, pitch, 40))
        }
    }

    @Test fun projectIndexKeepsLargeTargetsAndTapsDisplayedLandmarks() {
        assertEquals(listOf(0, 1, 2), projectIndexLandmarks(3, 600f, 12f, 48f))
        val landmarks = projectIndexLandmarks(100, 264f, 12f, 48f)
        assertEquals(listOf(0, 25, 50, 74, 99), landmarks)
        landmarks.forEachIndexed { cell, destination ->
            assertEquals(destination, landmarks[projectIndexScrubTarget(12f + cell * 48f + 24f, 12f, 48f, landmarks.size)])
        }
        assertTrue(projectIndexLandmarks(100, 119f, 12f, 48f).isEmpty())
    }

    @Test fun projectIndexLandmarkScrubStaysAnchoredThenReachesEveryDestination() {
        val height = 264f
        val landmarks = projectIndexLandmarks(100, height, 12f, 48f)
        landmarks.forEachIndexed { cell, anchor ->
            val down = 12f + cell * 48f + 24f
            for (offset in listOf(-8f, -1f, 0f, 1f, 8f)) {
                assertEquals(anchor, projectIndexLandmarkScrub(down + offset, down, anchor, height, 8f, 100))
            }
            val reached = (0..2640).map {
                projectIndexLandmarkScrub(it / 10f, down, anchor, height, 8f, 100)
            }
            assertEquals((0 until 100).toList(), reached.distinct())
            assertEquals(0, projectIndexLandmarkScrub(-100f, down, anchor, height, 8f, 100))
            assertEquals(99, projectIndexLandmarkScrub(1000f, down, anchor, height, 8f, 100))
        }
    }

    @Test fun projectIndexUsesCatalogIdentityWithoutChatRepositoryMetadata() {
        val project = CatalogProject("github:owner/repo", "m", "Project", "/project", "catalog/repo")
        val chat = session("chat", project.id, at = "2026-10-01T00:00:00Z")
        fun section(projects: List<CatalogProject>) = ChatListModel.byProject(
            snapshot.copy(projects = projects, sessions = listOf(chat)),
        ).single()
        assertEquals("catalog/repo", section(listOf(project)).repository)
        assertEquals("owner/repo", section(listOf(project.copy(repoFullName = null))).repository)
        assertEquals("owner/repo", section(emptyList()).repository)
        val local = project.copy(id = "local", repoFullName = null)
        assertNull(ChatListModel.byProject(snapshot.copy(projects = listOf(local),
            sessions = listOf(chat.copy(projectId = local.id)))).single().repository)
    }

    @Test fun projectIndexJumpsToRenderedHeadersAfterFamilyFolding() {
        val parent = session("parent", "p-zed", at = "2026-10-01T00:00:00Z")
        val sections = ChatListModel.home(snapshot.copy(sessions = listOf(
            parent.copy(id = "pin", pinned = true),
            parent,
            parent.copy(id = "child", openedBySessionId = "parent"),
            parent.copy(id = "other", projectId = "p-alpha"),
            parent.copy(id = "plain", projectId = "m:unassigned"),
        ), statusView = parents("child" to "parent")), HomeGrouping.Project)
        fun rendered(folded: Set<String>) = sections.map { it.copy(chats = ChatListModel.fold(it.chats, folded)) }
        fun assertDestinations(groups: List<HomeSection>, expected: List<Int>) {
            val targets = projectIndexTargets(groups)
            assertEquals(expected, targets)
            // Every shown row is a list item of its own (children too, so each can drag alone).
            val items = groups.flatMap { listOf(it.id) + it.chats.map(ChatItem::id) }
            assertEquals(groups.map(HomeSection::id), targets.map(items::get))
        }
        // The empty layout pins nothing, so "pin" lists in its project: header, pin, parent, child.
        assertDestinations(rendered(emptySet()), listOf(0, 4, 6, 8))
        // Folded, the child is no item and every later header moves up one.
        assertDestinations(rendered(setOf("parent")), listOf(0, 3, 5, 7))
        assertEquals(emptyList<Int>(), projectIndexTargets(emptyList()))
    }

    @Test fun projectIndexCountsFocusGapAndSectionTrailers() {
        val settled = HomeSection(
            "settled", HomeSection.Header.Tier(StatusTier.Settled),
            (1..ChatListModel.SETTLED_LIMIT + 1).map { ChatItem("s$it", "Chat $it", null) },
            previewLimit = ChatListModel.SETTLED_LIMIT,
        )
        val sections = listOf(
            HomeSection("focus", HomeSection.Header.Tier(StatusTier.Focus), emptyList()),
            settled,
            HomeSection("pins", HomeSection.Header.Pinned(), listOf(ChatItem("a", "A", null)), hiddenCount = 2, previewLimit = ChatListModel.PREVIEW_LIMIT),
        )
        // Focus: label then its empty drop hint. Settled: label, the fold limit of rows, "Show more".
        assertEquals(listOf(0, 2, ChatListModel.SETTLED_LIMIT + 4), projectIndexTargets(sections))
        // Expanded shows one more row before "Show less".
        assertEquals(listOf(0, 2, ChatListModel.SETTLED_LIMIT + 5), projectIndexTargets(sections, mapOf("settled" to ChatListModel.SETTLED_LIMIT)))
    }

    @Test fun internalTabsContributeStatusWithoutBecomingRows() {
        val parent = session("parent", "p-zed", at = "2026-10-01T00:00:00Z").copy(userId = "me")
        val tab = parent.copy(id = "tab", parentSessionId = "parent", status = "running", userId = "other")
        fun rows(vararg tabs: CatalogSession, owner: String? = null) = ChatListModel.home(
            snapshot.copy(sessions = listOf(parent) + tabs), HomeGrouping.Status, owner,
            today = LocalDate.parse("2026-10-01"), zone = ZoneOffset.UTC,
        ).flatMap { it.chats }
        assertEquals(listOf("parent"), rows(tab).map { it.id })
        assertEquals(ChatAttention.Running, rows(tab).single().attention)
        assertEquals(ChatAttention.Running, rows(tab, owner = "me").single().attention)
        assertNull(rows(tab.copy(status = "idle")).single().attention)
        assertEquals(ChatAttention.Failed, rows(tab.copy(status = "error")).single().attention)
        val waiting = tab.copy(id = "nested", parentSessionId = "tab", status = "requestPermission")
        assertEquals(ChatAttention.Waiting, rows(tab, waiting).single().attention)
        assertEquals(ChatAttention.Running, rows(tab.copy(isTabClosed = true)).single().attention)
        assertNull(rows(tab.copy(archived = true)).single().attention)
        assertNull(rows(tab.copy(childSessionPlacement = "side-panel")).single().attention)
        assertNull(rows(tab.copy(machineId = "another-machine")).single().attention)
        val unread = tab.copy(status = "completed", lastMessageAt = 20, lastReadAt = 10)
        assertEquals(ChatAttention.Unread, rows(unread).single().attention)
        assertNull(rows(unread.copy(isTabClosed = true)).single().attention)
        val opened = tab.copy(parentSessionId = null, openedBySessionId = "parent")
        assertNull(rows(opened).first().attention)
        assertEquals(ChatAttention.Running, ChatListModel.groups(snapshot.copy(sessions = listOf(parent, tab))).flatMap { it.chats }.single().attention)
    }

    @Test fun pinnedGroupLeadsEveryViewWithoutDuplicates() {
        for (grouping in HomeGrouping.entries) {
            val sections = ChatListModel.home(snapshot, grouping)
            assertEquals("pinned", sections.first().id)
            assertEquals(listOf("5"), sections.first().chats.map { it.id })
            assertEquals(1, sections.flatMap { it.chats }.count { it.id == "5" })
        }
        val mine = snapshot.copy(sessions = snapshot.sessions.map { it.copy(userId = if (it.pinned) "other" else "me") })
        assertFalse(ChatListModel.home(mine, HomeGrouping.Time, "me").any { it.id == "pinned" })
        // The runtime's layout carries the child under its pinned parent.
        val pinnedLayout = StatusViewLayout(pinned = listOf(StatusViewPinGroup(null, null, listOf(StatusViewRow("parent", StatusTier.Pinned, listOf(StatusViewRow("child", StatusTier.Pinned)))))))
        val family = snapshot.copy(
            sessions = listOf(
                session("parent", "p-zed", pinned = true, at = "2026-10-01T00:00:00Z"),
                session("child", "p-alpha", at = "2026-10-06T00:00:00Z").copy(openedBySessionId = "parent"),
            ),
            statusView = StatusView(pinnedLayout, pinnedLayout, parents = mapOf("child" to "parent")),
        )
        for (grouping in HomeGrouping.entries) {
            assertEquals(listOf("parent", "child"), ChatListModel.home(family, grouping).first().chats.map { it.id })
        }
    }

    @Test fun childrenAlwaysFollowParentBucketAcrossProjectsDatesAndStatuses() {
        val parent = session("parent", "p-zed", at = "2026-10-01T00:00:00Z")
        val child = session("child", "p-alpha", status = "running", at = "2026-10-06T00:00:00Z").copy(openedBySessionId = "parent")
        val tab = session("tab", "p-alpha", status = "waiting", at = "2026-10-06T00:00:00Z").copy(parentSessionId = "parent")
        val data = snapshot.copy(sessions = listOf(child, tab, parent), statusView = parents("child" to "parent"))
        // Tabs belong to their conversation and never list (web `sessionListAtom`).
        val expected = listOf("parent", "child")
        val time = ChatListModel.timeline(data, LocalDate.parse("2026-10-06"), ZoneOffset.UTC)
        assertEquals(1, time.size)
        assertEquals(TimeBucket.Week, time.single().bucket)
        assertEquals(expected, time.single().chats.map { it.id })
        val projects = ChatListModel.byProject(data)
        assertEquals(1, projects.size)
        assertEquals(expected, projects.single().chats.map { it.id })
        assertEquals(listOf(null, "parent"), projects.single().chats.map { it.nestedUnder })
    }

    @Test fun settledLimitNeverCutsThroughFamily() {
        val chats = (1..21).flatMap { index -> listOf(ChatItem("p$index", "Parent", null), ChatItem("c$index", "Child", null, nestedUnder = "p$index")) }
        assertFalse(HomeSection("focus", HomeSection.Header.Tier(StatusTier.Focus), chats).hasMore(0))
        val section = HomeSection("settled", HomeSection.Header.Tier(StatusTier.Settled), chats, previewLimit = ChatListModel.SETTLED_LIMIT)
        assertTrue(section.hasMore(0))
        assertEquals(21, section.rootCount)
        assertEquals(40, section.visibleChats(0).size)
        assertEquals("c20", section.visibleChats(0).last().id)
        assertEquals(42, section.visibleChats(ChatListModel.SETTLED_LIMIT).size)
        assertTrue(section.hasLess(ChatListModel.SETTLED_LIMIT))
    }

    @Test fun settledPlaceholderGroupsSiblingsAndSafeBatchArchiveSkipsUnsafeParent() {
        val now = 1_760_000_000_000L
        val parent = session("live-parent", "p-zed", at = "2026-10-06T00:00:00Z")
        val done1 = session("done-1", "p-zed", at = "2026-09-01T00:00:00Z").copy(openedBySessionId = "live-parent", settledAt = now - 40 * 86_400_000L)
        val done2 = session("done-2", "p-zed", at = "2026-10-01T00:00:00Z").copy(openedBySessionId = "live-parent", settledAt = now - 2 * 86_400_000L)
        val unsafeParent = session("sp", "p-zed", at = "2026-09-01T00:00:00Z").copy(settledAt = now - 40 * 86_400_000L)
        val activeKid = session("ak", "p-zed", at = "2026-10-05T00:00:00Z").copy(openedBySessionId = "sp")
        val leaf = session("leaf", "p-zed", at = "2026-09-01T00:00:00Z").copy(settledAt = now - 40 * 86_400_000L)

        val view = StatusView(
            team = StatusViewLayout(
                focus = listOf(StatusViewRow("live-parent", StatusTier.Focus, activityAt = now), StatusViewRow("ak", StatusTier.Focus, activityAt = now)),
                settled = listOf(
                    StatusViewRow("done-1", StatusTier.Settled, activityAt = now, canManage = true, placeholderParentId = "live-parent"),
                    StatusViewRow("done-2", StatusTier.Settled, activityAt = now, canManage = true, placeholderParentId = "live-parent"),
                    StatusViewRow("sp", StatusTier.Settled, activityAt = now, canManage = true),
                    StatusViewRow("leaf", StatusTier.Settled, activityAt = now, canManage = true),
                ),
            ),
            mine = StatusViewLayout(),
        )
        val snap = CatalogSnapshot(
            revision = 1,
            projects = listOf(CatalogProject("p-zed", "m", "zed", "/z")),
            sessions = listOf(parent, done1, done2, unsafeParent, activeKid, leaf),
            machineIds = listOf("m"),
            statusView = view,
        )
        val settled = ChatListModel.home(snap, HomeGrouping.Status).first { it.id == ChatListModel.tierKey(StatusTier.Settled) }
        assertEquals(4, settled.conversationCount)
        assertEquals(3, settled.rootCount)
        assertEquals(listOf("placeholder:live-parent", "done-1", "done-2", "sp", "leaf"), settled.chats.map { it.id })
        assertEquals("live-parent", settled.chats.first().placeholderForId)

        val safe = ChatListModel.settledArchiveTargets(settled, snap.sessions, now, days = null)
        assertEquals(listOf("done-1", "done-2", "leaf"), safe)
        val safeOld = ChatListModel.settledArchiveTargets(settled, snap.sessions, now, days = 30)
        assertEquals(listOf("done-1", "leaf"), safeOld)
    }

    private val snapshot = CatalogSnapshot(
        revision = 1,
        projects = listOf(
            CatalogProject("p-zed", "m", "zed", "/z"),
            CatalogProject("p-alpha", "m", "Alpha", "/a"),
            CatalogProject("p-empty", "m", "empty", "/e"),
            CatalogProject("m:unassigned", "m", "", ""),
        ),
        sessions = listOf(
            session("1", "p-zed", at = "2026-10-01T00:00:00Z"),
            session("2", "p-zed", status = "running", at = "2026-10-03T00:00:00Z"),
            session("3", "p-alpha", status = "waiting", at = "2026-10-02T00:00:00Z"),
            session("4", "p-alpha", archived = true, at = "2026-10-04T00:00:00Z"),
            session("5", "p-zed", pinned = true, at = "2026-10-05T00:00:00Z"),
            session("6", "m:unassigned", status = "error", at = "2026-10-06T00:00:00Z"),
        ),
        machineIds = listOf("m"),
    )

    @Test
    fun groupsPinnedFirstProjectsByNameChatsLastAndHidesArchivedAndEmpty() {
        val groups = ChatListModel.groups(snapshot)
        assertEquals(listOf("pinned", "p-alpha", "p-zed", "chats"), groups.map { it.id })
        assertEquals(listOf("5"), groups[0].chats.map { it.id })
        assertEquals(listOf("3"), groups[1].chats.map { it.id })
        // Newest first within a group.
        assertEquals(listOf("2", "1"), groups[2].chats.map { it.id })
    }

    @Test
    fun mapsStatusesToAttentionAndRanksWaitingAboveRunning() {
        val groups = ChatListModel.groups(snapshot).associateBy { it.id }
        assertEquals(ChatAttention.Running, groups.getValue("p-zed").chats.first().attention)
        assertNull(groups.getValue("p-zed").chats.last().attention)
        assertEquals(ChatAttention.Failed, groups.getValue("chats").chats.single().attention)
        val mixed = ChatGroup("x", "x", ChatGroup.Kind.Project, listOf(ChatItem("u", "u", ChatAttention.Unread), ChatItem("a", "a", ChatAttention.Running), ChatItem("b", "b", ChatAttention.Waiting)))
        assertEquals(ChatAttention.Waiting, mixed.mostUrgent)
        val failed = mixed.copy(chats = mixed.chats + ChatItem("c", "c", ChatAttention.Failed))
        assertEquals(ChatAttention.Waiting, failed.mostUrgent)
        val terminalOnly = ChatGroup("x", "x", ChatGroup.Kind.Project, listOf(ChatItem("u", "u", ChatAttention.Unread), ChatItem("c", "c", ChatAttention.Failed)))
        assertEquals(ChatAttention.Failed, terminalOnly.mostUrgent)
    }

    @Test
    fun searchKeepsOnlyMatchingChatsAndDropsEmptyGroups() {
        val groups = ChatListModel.groups(snapshot)
        val result = ChatListModel.search(groups, " chat 3 ")
        assertEquals(listOf("p-alpha"), result.map { it.id })
        assertEquals(groups, ChatListModel.search(groups, "  "))
    }

    @Test
    fun timelineBucketsByDayNewestFirstWithProjectNames() {
        val today = LocalDate.parse("2026-10-06")
        val sections = ChatListModel.timeline(snapshot, today, ZoneOffset.UTC)
        assertEquals(listOf(TimeBucket.Today, TimeBucket.Yesterday, TimeBucket.Week), sections.map { it.bucket })
        assertEquals(listOf("6"), sections[0].chats.map { it.id })
        assertEquals("", sections[0].chats.single().place)
        assertEquals(listOf("5"), sections[1].chats.map { it.id })
        // Archived #4 is hidden; the rest are newest first and carry their project.
        assertEquals(listOf("2", "3", "1"), sections[2].chats.map { it.id })
        assertEquals(listOf("zed", "Alpha", "zed"), sections[2].chats.map { it.place })
    }

    @Test
    fun bucketBoundariesAndUnparseableDates() {
        val today = LocalDate.parse("2026-10-31")
        fun bucket(at: String) = ChatListModel.bucket(at, today, ZoneOffset.UTC)
        assertEquals(TimeBucket.Today, bucket("2026-10-31T23:59:00Z"))
        assertEquals(TimeBucket.Yesterday, bucket("2026-10-30T00:00:00Z"))
        assertEquals(TimeBucket.Week, bucket("2026-10-24T12:00:00Z"))
        assertEquals(TimeBucket.Month, bucket("2026-10-01T12:00:00Z"))
        assertEquals(TimeBucket.Older, bucket("2026-09-01T12:00:00Z"))
        assertEquals(TimeBucket.Older, bucket("not a date"))
    }

    @Test
    fun timelineSearchMatchesTitleOrProject() {
        val sections = ChatListModel.timeline(snapshot, LocalDate.parse("2026-10-06"), ZoneOffset.UTC)
        assertEquals(listOf("3"), ChatListModel.searchTimeline(sections, "alpha").flatMap { section -> section.chats.map { it.id } })
        assertEquals(listOf("6"), ChatListModel.searchTimeline(sections, "chat 6").flatMap { section -> section.chats.map { it.id } })
    }

    @Test
    fun attentionFollowsWebPriority() {
        val base = session("a", "p-zed", at = "2026-10-01T00:00:00Z")
        assertNull(ChatListModel.attention(base))
        // A reply the user has not read yet; no read mark at all counts as unread.
        assertEquals(ChatAttention.Unread, ChatListModel.attention(base.copy(lastMessageAt = 20, lastReadAt = 10)))
        assertEquals(ChatAttention.Unread, ChatListModel.attention(base.copy(lastMessageAt = 20)))
        assertNull(ChatListModel.attention(base.copy(lastMessageAt = 20, lastReadAt = 20)))
        // An open question outranks unread and failure, while a running turn still shows as working.
        assertEquals(ChatAttention.Waiting, ChatListModel.attention(base.copy(lastMessageAt = 20, awaitingUserSince = 15)))
        assertEquals(ChatAttention.Running, ChatListModel.attention(base.copy(status = "running", awaitingUserSince = 15)))
        assertEquals(ChatAttention.Waiting, ChatListModel.attention(base.copy(status = "error", awaitingUserSince = 15)))
        assertEquals(ChatAttention.Failed, ChatListModel.attention(base.copy(status = "error", lastMessageAt = 20)))
    }

    @Test
    fun rowsCarryActivityBranchLatestPrAndRepoPlace() {
        val activity = Instant.parse("2026-10-06T08:00:00Z").toEpochMilli()
        val withRepo = snapshot.copy(
            projects = snapshot.projects.map { if (it.id == "p-alpha") it.copy(repoFullName = "lody/alpha") else it },
            sessions = snapshot.sessions.map {
                if (it.id != "3") it else it.copy(
                    lastMessageAt = activity,
                    lastReadAt = activity,
                    branchName = "feat/rows",
                    pullRequests = listOf(CatalogPullRequest("lody/alpha", 1, "closed"), CatalogPullRequest("lody/alpha", 2, "merged")),
                )
            },
        )
        val sections = ChatListModel.timeline(withRepo, LocalDate.parse("2026-10-06"), ZoneOffset.UTC)
        // The last message moves #3 into today, ahead of #6 (created at midnight).
        assertEquals(listOf("3", "6"), sections[0].chats.map { it.id })
        val row = sections[0].chats[0]
        assertEquals(activity, row.activityAt)
        assertEquals("Alpha", row.place)
        assertEquals("lody/alpha", row.repository)
        assertTrue(row.placeIsRepo)
        assertEquals("feat/rows", row.branch)
        assertEquals("merged", row.prStatus)
        assertFalse(sections[2].chats.first { it.id == "2" }.placeIsRepo)
    }

    @Test
    fun rowsShowTheLatestPrAsQueuedWhileItWaitsInTheMergeQueue() {
        fun status(vararg prs: CatalogPullRequest): String {
            val queued = snapshot.copy(sessions = snapshot.sessions.map { if (it.id != "3") it else it.copy(pullRequests = prs.toList()) })
            return ChatListModel.timeline(queued, LocalDate.parse("2026-10-06"), ZoneOffset.UTC)
                .flatMap { it.chats }.first { it.id == "3" }.prStatus
        }
        assertEquals("queued", status(CatalogPullRequest("lody/alpha", 2, "open", merge = "q")))
        assertEquals("merged", status(CatalogPullRequest("lody/alpha", 2, "merged", merge = "q")))
    }

    @Test
    fun compactAgeUnits() {
        val now = Instant.parse("2026-10-31T12:00:00Z").toEpochMilli()
        fun age(seconds: Long) = ChatListModel.age(now - seconds * 1000, now, ZoneOffset.UTC)
        assertEquals(ChatListModel.Age.Now, age(59))
        assertEquals(ChatListModel.Age.Minutes(5), age(5 * 60))
        assertEquals(ChatListModel.Age.Hours(23), age(23 * 3600 + 59 * 60))
        assertEquals(ChatListModel.Age.Days(6), age(6 * 86400))
        assertEquals(ChatListModel.Age.Date(LocalDate.parse("2026-10-24")), age(7 * 86400))
    }

    @Test
    fun projectCardsCountEachChatUnderItsMostPressingState() {
        val base = session("a", "p-zed", at = "2026-10-01T00:00:00Z")
        fun pr(status: String, ci: String? = null) = listOf(CatalogPullRequest("lody/zed", 1, status, ci))
        fun card(session: CatalogSession) = ProjectCards.pressing(session)
        assertEquals(ProjectCard.Summary.Open, card(base))
        assertEquals(ProjectCard.Summary.Attention, card(base.copy(status = "error")))
        assertEquals(ProjectCard.Summary.Attention, card(base.copy(awaitingUserSince = 1)))
        // Running wins over unread and over red CI: it may be fixing exactly that.
        assertEquals(ProjectCard.Summary.Running, card(base.copy(status = "running", lastMessageAt = 5, pullRequests = pr("open", "f"))))
        // Red CI outranks unread; a draft only after unread.
        assertEquals(ProjectCard.Summary.Attention, card(base.copy(lastMessageAt = 5, pullRequests = pr("open", "e"))))
        assertEquals(ProjectCard.Summary.Finished, card(base.copy(lastMessageAt = 5, pullRequests = pr("draft"))))
        assertEquals(ProjectCard.Summary.Attention, card(base.copy(pullRequests = pr("draft"))))
        assertEquals(ProjectCard.Summary.PullRequests, card(base.copy(pullRequests = pr("open", "p"))))
        // A merged or closed PR is done.
        assertEquals(ProjectCard.Summary.Open, card(base.copy(pullRequests = pr("merged", "f"))))
    }

    @Test
    fun failedLatestTurnNeedsYouUntilALaterTurnFinishes() {
        val base = session("a", "p-zed", at = "2026-10-01T00:00:00Z")
        val failed = base.copy(lastHandledUserMsgId = "turn-2", lastFailedUserMsgId = "turn-2")
        assertEquals(ChatAttention.Failed, ChatListModel.attention(failed))
        assertEquals(ProjectCard.Summary.Attention, ProjectCards.pressing(failed))
        // Working again after the failure: the agent may be fixing it.
        val retrying = failed.copy(status = "running")
        assertEquals(ChatAttention.Running, ChatListModel.attention(retrying))
        assertEquals(ProjectCard.Summary.Running, ProjectCards.pressing(retrying))
        // A later handled or canceled turn moves the handled pointer and retires the marker.
        val recovered = failed.copy(lastHandledUserMsgId = "turn-3")
        assertNull(ChatListModel.attention(recovered))
        assertEquals(ProjectCard.Summary.Open, ProjectCards.pressing(recovered))
        // The cached catalog keeps the failure across a restart.
        val restored = CatalogJson.session(base, JSONObject(CatalogJson.putSession(failed).toString()))
        assertEquals(ChatAttention.Failed, ChatListModel.attention(restored))
        // Viewing or closing the failed Tab retires the list failure mark and persists across cache reloads.
        val seen = failed.copy(lastSeenFailedUserMsgId = "turn-2")
        assertNull(ChatListModel.attention(seen))
        val restoredSeen = CatalogJson.session(base, JSONObject(CatalogJson.putSession(seen).toString()))
        assertNull(ChatListModel.attention(restoredSeen))
        assertNull(ChatListModel.attention(failed.copy(isTabClosed = true)))
        // Waiting and running sibling Tabs outrank an unseen failed main Tab.
        val runningTab = base.copy(id = "tab-run", parentSessionId = failed.id, status = "running")
        val waitingTab = base.copy(id = "tab-wait", parentSessionId = failed.id, status = "requestPermission")
        val withRunning = snapshot.copy(sessions = listOf(failed, runningTab))
        assertEquals(ChatAttention.Running, ChatListModel.home(withRunning, HomeGrouping.Time).flatMap { it.chats }.first { it.id == failed.id }.attention)
        val withWaiting = snapshot.copy(sessions = listOf(failed, waitingTab))
        assertEquals(ChatAttention.Waiting, ChatListModel.home(withWaiting, HomeGrouping.Time).flatMap { it.chats }.first { it.id == failed.id }.attention)
    }

    @Test
    fun byProjectOrdersByLatestActivityWithChatsAsAGroup() {
        val sections = ChatListModel.byProject(snapshot)
        assertEquals(listOf(HomeSection.Header.Chats, HomeSection.Header.Project("p-zed", "zed"), HomeSection.Header.Project("p-alpha", "Alpha")), sections.map { it.header })
        assertEquals(listOf("5", "2", "1"), sections[1].chats.map { it.id })
    }

    @Test
    fun ciLettersMatchWeb() {
        assertEquals(listOf("pass", "fail", "fail", "pending", "expected", ""), listOf("s", "f", "e", "p", "x", null).map(ChatListModel::ci))
    }

    @Test
    fun myTasksKeepOnlyTheOwnersChats() {
        val owned = snapshot.copy(sessions = snapshot.sessions.map { if (it.id in setOf("2", "6")) it.copy(userId = "me") else it.copy(userId = "teammate") })
        fun ids(owner: String?) = ChatListModel.home(owned, HomeGrouping.Time, owner, LocalDate.parse("2026-10-06"), ZoneOffset.UTC).flatMap { section -> section.chats.map { it.id } }
        assertEquals(listOf("6", "2"), ids("me"))
        assertEquals(listOf("5", "6", "2", "3", "1"), ids(null))
        val team = ChatListModel.home(owned, HomeGrouping.Time).flatMap { it.chats }
        team.forEach { chat -> assertEquals(owned.sessions.first { it.id == chat.id }.userId, chat.ownerId) }
        // Chats without an owner (older caches) are not anyone's.
        assertEquals(emptyList<String>(), ids("nobody"))
    }

    /** A catalog Status view carrying only the runtime's resolved parents (empty layouts). */
    private fun parents(vararg pairs: Pair<String, String>) = StatusView(StatusViewLayout(), StatusViewLayout(), parents = mapOf(*pairs))

    @Test
    fun nestsOpenedChatsUnderTheirRootOpenerInTheSameGroup() {
        // The runtime resolved #1 and #5 (opened from a Tab of #2) under #2; native code only follows that map.
        val opened = snapshot.copy(
            sessions = snapshot.sessions + CatalogSession("t", "m", "p-zed", "Tab", "idle", false, false, "2026-09-01T00:00:00Z", parentSessionId = "2"),
            statusView = parents("1" to "2", "5" to "2"),
        )
        val zed = ChatListModel.byProject(opened).first { it.header == HomeSection.Header.Project("p-zed", "zed") }.chats
        // The family takes its freshest member's (#5) place; the Tab itself never lists.
        assertEquals(listOf("2", "5", "1"), zed.map { it.id })
        assertEquals(listOf(null, "2", "2"), zed.map { it.nestedUnder })
        assertEquals(listOf(false, false, true), zed.map { it.lastChild })
        // Children drop a project that repeats their opener's.
        assertEquals(listOf("zed", "", ""), zed.map { it.place })
        assertTrue(zed[0].treeParent)
        assertEquals(listOf(2, 0, 0), zed.map { it.childCount })
        // A child from a different project follows its parent and retains its project label.
        val other = opened.copy(statusView = parents("1" to "2", "5" to "2", "3" to "2"))
        val crossProject = ChatListModel.byProject(other).first { it.header == HomeSection.Header.Project("p-zed", "zed") }.chats.first { it.id == "3" }
        assertEquals("2", crossProject.nestedUnder)
        assertEquals("Alpha", crossProject.place)
    }

    @Test
    fun foldingKeepsParentStatusSeparateFromChildStatus() {
        val chats = listOf(
            ChatItem("p", "p", null, treeParent = true),
            ChatItem("a", "a", ChatAttention.Running, nestedUnder = "p"),
            ChatItem("b", "b", ChatAttention.Waiting, nestedUnder = "p", lastChild = true),
            ChatItem("q", "q", null),
        )
        assertEquals(chats, ChatListModel.fold(chats, emptySet()))
        val folded = ChatListModel.fold(chats, setOf("p"))
        assertEquals(listOf("p", "q"), folded.map { it.id })
        assertEquals(null, folded[0].attention)
        assertEquals(ChatAttention.Waiting, folded[0].childAttention)
        val runningParent = chats.map { if (it.id == "p") it.copy(attention = ChatAttention.Failed) else it }
        val separate = ChatListModel.fold(runningParent, setOf("p"))[0]
        assertEquals(ChatAttention.Failed, separate.attention)
        assertEquals(ChatAttention.Waiting, separate.childAttention)
    }
    @Test
    fun explicitlySettledConversationsCollectInOneSettledGroupAtTheEndOfTimeAndProjectGroupings() {
        // The runtime's layout: settled rows newest settle first; a quiet Focus row is only marked idle.
        val layout = StatusViewLayout(
            focus = listOf(StatusViewRow("2", StatusTier.Focus), StatusViewRow("3", StatusTier.Focus, idle = true), StatusViewRow("6", StatusTier.Focus)),
            settled = listOf(StatusViewRow("1", StatusTier.Settled, canManage = true)),
            pinned = listOf(StatusViewPinGroup(null, null, listOf(StatusViewRow("5", StatusTier.Pinned)))),
        )
        val data = snapshot.copy(statusView = StatusView(layout, layout))
        for (grouping in listOf(HomeGrouping.Time, HomeGrouping.Project)) {
            val sections = ChatListModel.home(data, grouping, today = LocalDate.parse("2026-10-06"), zone = ZoneOffset.UTC)
            val settled = sections.last()
            assertEquals("status-settled", settled.id)
            assertEquals(HomeSection.Header.Tier(StatusTier.Settled), settled.header)
            assertEquals(listOf("1"), settled.chats.map { it.id })
            // The global group names each row's project, starts collapsed and keeps the layout's facts.
            assertTrue(settled.showsPlace)
            assertEquals("zed", settled.chats.single().place)
            assertEquals(StatusTier.Settled, settled.chats.single().tier)
            assertTrue(ChatListModel.collapsedByDefault(settled.id))
            assertEquals(1, sections.flatMap { it.chats }.count { it.id == "1" })
            // Seven quiet days never settle: the row stays in its group with the idle mark.
            assertTrue(sections.dropLast(1).flatMap { it.chats }.first { it.id == "3" }.idle)
        }
        // The empty Settled header remains available.
        val none = StatusViewLayout(focus = layout.focus + StatusViewRow("1", StatusTier.Focus))
        assertEquals("status-settled", ChatListModel.home(snapshot.copy(statusView = StatusView(none, none)), HomeGrouping.Time).last().id)
    }

    @Test
    fun foldedOpenerShowsWaitingThenWorkingThenFailedThenUnreadWithCounts() {
        val chats = listOf(
            ChatItem("p", "p", null, treeParent = true),
            ChatItem("a", "a", ChatAttention.Failed, nestedUnder = "p"),
            ChatItem("b", "b", ChatAttention.Running, nestedUnder = "p"),
            ChatItem("c", "c", ChatAttention.Unread, nestedUnder = "p"),
            ChatItem("d", "d", ChatAttention.Failed, nestedUnder = "p", lastChild = true),
        )
        val folded = ChatListModel.fold(chats, setOf("p")).single()
        assertEquals(ChatAttention.Running, folded.childAttention)
        assertEquals(mapOf(ChatAttention.Running to 1, ChatAttention.Failed to 2, ChatAttention.Unread to 1), folded.childCounts)
        val waiting = ChatListModel.fold(chats + ChatItem("e", "e", ChatAttention.Waiting, nestedUnder = "p"), setOf("p")).single()
        assertEquals(ChatAttention.Waiting, waiting.childAttention)
        assertEquals(ChatAttention.Failed, ChatListModel.fold(chats.filter { it.attention != ChatAttention.Running }, setOf("p")).single().childAttention)
    }

    @Test
    fun parentPickerOffersActiveConversationsOutsideTheOwnSubtree() {
        val data = snapshot.copy(
            sessions = snapshot.sessions + CatalogSession("t", "m", "p-zed", "Tab", "idle", false, false, "2026-09-01T00:00:00Z", parentSessionId = "2"),
            statusView = parents("1" to "2", "3" to "1"),
        )
        // Itself, its sub-conversations at any depth, archived chats and Tabs are never candidates.
        assertEquals(listOf("6", "5"), ChatListModel.parentCandidates(data, "2").map { it.id })
        assertEquals("2", ChatListModel.parentOf(data, "1"))
        assertNull(ChatListModel.parentOf(data, "2"))
    }

    @Test
    fun undoingASettleOnAPinnedRowPinsItBackInPlace() {
        val layout = StatusViewLayout(pinned = listOf(
            StatusViewPinGroup(null, null, listOf(StatusViewRow("5", StatusTier.Pinned))),
            StatusViewPinGroup("s", "Release", listOf(StatusViewRow("a", StatusTier.Pinned), StatusViewRow("b", StatusTier.Pinned))),
        ))
        val places = ChatListModel.pinPlaces(layout)
        assertEquals(ChatListModel.PinPlace("s", "b"), places["a"])
        assertEquals(ChatListModel.PinPlace("s", null), places["b"])
        val pinned = session("a", "p-zed", pinned = true, at = "2026-10-01T00:00:00Z").copy(pinSectionId = "s")
        assertEquals(
            listOf(
                app.lody.android.runtime.StatusViewCommand.MoveToFocus("a", false),
                app.lody.android.runtime.StatusViewCommand.Move("a", app.lody.android.runtime.StatusViewTarget.Pinned("s"), "b"),
            ),
            ChatListModel.restore(listOf(pinned), listOf("a"), StatusTier.Pinned, now = 0, pins = places),
        )
        // An unpinned row restores its tier only.
        assertEquals(listOf(app.lody.android.runtime.StatusViewCommand.MoveToFocus("a", false)),
            ChatListModel.restore(listOf(pinned.copy(pinned = false)), listOf("a"), StatusTier.Focus, now = 0, pins = places))
    }
}
