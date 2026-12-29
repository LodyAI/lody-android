package app.lody.android.home

import app.lody.android.runtime.CatalogJson
import app.lody.android.runtime.CatalogProject
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.PinSection
import app.lody.android.runtime.StatusTier
import app.lody.android.runtime.StatusView
import app.lody.android.runtime.StatusViewCommand
import app.lody.android.runtime.StatusViewJson
import app.lody.android.runtime.StatusViewTarget
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Home renders the runtime's Status view layout exactly as given (the shared `StatusViewLayout`
 * JSON, synthetic here) and turns drags and menu items into the shared planner's commands.
 */
class StatusViewTest {
    private fun session(id: String, at: Long, vararg extra: Pair<String, Any>) = CatalogSession(id, "m", "p", "Chat $id", "idle", false, false, "2026-11-01T00:00:00Z", lastMessageAt = at)

    private fun row(id: String, tier: String, vararg fields: Pair<String, Any?>) = JSONObject().put("id", id).put("tier", tier)
        .put("canManage", true).put("canPrefer", true).apply { fields.forEach { (k, v) -> put(k, v ?: JSONObject.NULL) } }

    /** The catalog `statusView` the runtime computes; order deliberately disagrees with activity time. */
    private val layoutJson = JSONObject()
        .put("pinned", JSONArray()
            .put(JSONObject().put("sectionId", JSONObject.NULL).put("name", JSONObject.NULL).put("rows", JSONArray().put(row("pin", "pinned"))).put("hiddenCount", 0))
            .put(JSONObject().put("sectionId", "maint").put("name", "Maintenance").put("rows", JSONArray()).put("hiddenCount", 2)))
        .put("focus", JSONArray()
            .put(row("old", "focus", "children" to JSONArray().put(row("kid", "focus"))))
            .put(row("woke", "focus", "woken" to true, "unread" to true, "activityAt" to 9_000))
            .put(row("new", "focus", "idle" to true)))
        .put("later", JSONArray().put(row("snoozed", "later", "snoozedUntil" to 50_000)))
        .put("settled", JSONArray())
        .put("canManageSections", true)
        .put("nextChangeAt", 50_000)

    private val sessions = listOf(
        session("pin", 1).copy(pinned = true),
        session("old", 2),
        session("kid", 3).copy(openedBySessionId = "old"),
        session("woke", 4).copy(lastReadAt = 4, snoozedUntil = 9_000),
        session("new", 8),
        session("snoozed", 7),
        session("tab", 9).copy(parentSessionId = "old"),
    )

    private fun snapshot(view: StatusView? = StatusViewJson.statusView(JSONObject().put("mine", layoutJson).put("team", layoutJson).put("nowMs", 1_000).put("sectionsLoaded", true)
        .put("parents", JSONObject().put("kid", "old")))) = CatalogSnapshot(
        1, listOf(CatalogProject("p", "m", "Lody", "/l")), sessions, listOf("m"), statusView = view,
        pinSections = listOf(PinSection("maint", "Maintenance", "a0")),
    )

    private fun home(grouping: HomeGrouping, view: StatusView? = snapshot().statusView) =
        ChatListModel.home(snapshot(view), grouping, today = LocalDate.parse("2026-11-01"), zone = ZoneOffset.UTC)

    @Test fun statusGroupingListsPinSectionsThenTiersInLayoutOrder() {
        val sections = home(HomeGrouping.Status)
        assertEquals(listOf("pinned", "pin-maint", "status-focus", "status-later", "status-settled"), sections.map { it.id })
        assertEquals(HomeSection.Header.Pinned("maint", "Maintenance"), sections[1].header)
        assertEquals(2, sections[1].hiddenCount)
        // Layout order, not newest activity; the opened child stays under its opener.
        assertEquals(listOf("old", "kid", "woke", "new"), sections[2].chats.map { it.id })
        assertEquals(listOf(null, "old", null, null), sections[2].chats.map { it.nestedUnder })
        assertEquals(1, sections[2].chats.first().childCount)
        // A woken conversation is unread from the layout even though the catalog says read.
        val woke = sections[2].chats.first { it.id == "woke" }
        assertEquals(ChatAttention.Unread, woke.attention)
        assertEquals(9_000L, woke.activityAt)
        assertEquals(50_000L, sections[3].chats.single().snoozedUntil)
        assertEquals(StatusTier.Later, sections[3].chats.single().tier)
    }

    @Test fun focusAlwaysListsAndLaterAndSettledStartCollapsed() {
        val empty = StatusViewJson.statusView(JSONObject().put("mine", JSONObject()).put("team", JSONObject()))
        assertEquals(listOf("status-focus", "status-settled"), home(HomeGrouping.Status, empty).map { it.id })
        assertTrue(ChatListModel.collapsedByDefault("status-later"))
        assertTrue(ChatListModel.collapsedByDefault("status-settled"))
        assertFalse(ChatListModel.collapsedByDefault("status-focus"))
        assertFalse(ChatListModel.collapsedByDefault("pinned"))
    }

    @Test fun settledParentLeavesActiveChildVisibleInEveryGrouping() {
        val layout = JSONObject().put("focus", JSONArray().put(row("kid", "focus")))
            .put("settled", JSONArray().put(row("old", "settled")))
        val view = StatusViewJson.statusView(JSONObject().put("mine", layout).put("team", layout)
            .put("parents", JSONObject().put("kid", "old")))
        for (grouping in HomeGrouping.entries) {
            val sections = home(grouping, view)
            assertEquals("status-settled", sections.last().id)
            assertEquals(listOf("old"), sections.last().chats.map { it.id })
            val child = sections.dropLast(1).flatMap { it.chats }.single { it.id == "kid" }
            assertNull(child.nestedUnder)
            assertEquals(StatusTier.Focus, child.tier)
        }
    }

    @Test fun otherGroupingsExtractLaterBeforeSettledAndApplyWokenActivity() {
        val sections = home(HomeGrouping.Time)
        assertEquals(listOf("pinned", "pin-maint"), sections.take(2).map { it.id })
        assertEquals(listOf("status-later", "status-settled"), sections.takeLast(2).map { it.id })
        assertEquals(listOf("snoozed"), sections[sections.size - 2].chats.map { it.id })
        assertEquals(StatusTier.Later, sections[sections.size - 2].chats.single().tier)
        assertTrue(sections[sections.size - 2].showsPlace)
        val active = sections.drop(2).dropLast(2).flatMap { it.chats }
        // Woken snooze rises to the top with its layout wake-up activity and unread state.
        assertEquals(listOf("woke", "new", "old", "kid"), active.map { it.id })
        assertEquals(9_000L, active.first().activityAt)
        assertEquals(ChatAttention.Unread, active.first().attention)
    }

    @Test fun unreadMessageAtNullSuppressesUnreadAndReadReceipts() {
        val quiet = session("quiet", 10).copy(hasUnreadMessageAt = true, unreadMessageAt = null)
        val quietTab = session("quiet-tab", 11).copy(parentSessionId = "new", hasUnreadMessageAt = true, unreadMessageAt = null)
        val data = snapshot().copy(sessions = snapshot().sessions + listOf(quiet, quietTab))
        assertFalse(ChatListModel.isUnread(quiet))
        assertFalse(ChatListModel.isUnread(quietTab))
        val newRow = ChatListModel.home(data, HomeGrouping.Status).flatMap { it.chats }.first { it.id == "new" }
        assertNull(newRow.attention)
        assertEquals(emptyList<ChatListModel.ReadReceipt>(), ChatListModel.readReceipts(data, "quiet", 20_000L))
        assertEquals(emptyList<ChatListModel.ReadReceipt>(), ChatListModel.markAllReadPlan(data, now = 20_000L).receipts.filter { it.sessionId == "quiet" || it.sessionId == "quiet-tab" })
        // Round-trip tri-state through CatalogJson.
        val encoded = JSONObject(CatalogJson.putSession(quiet).toString())
        assertTrue(encoded.has("unreadMessageAt"))
        assertTrue(encoded.isNull("unreadMessageAt"))
        val decoded = CatalogJson.session(session("quiet", 10), encoded)
        assertTrue(decoded.hasUnreadMessageAt)
        assertNull(decoded.unreadMessageAt)
    }

    @Test fun myTasksDoesNotLeakTeammatePinnedOrSettledParentsInTimeOrProject() {
        val teammatePinned = session("team-pin", 5).copy(userId = "bob", pinned = true)
        val myChild = session("my-child", 6).copy(userId = "me", openedBySessionId = "team-pin")
        val teamLayout = JSONObject()
            .put("pinned", JSONArray().put(JSONObject().put("sectionId", JSONObject.NULL).put("rows", JSONArray().put(row("team-pin", "pinned", "children" to JSONArray().put(row("my-child", "pinned")))))))
            .put("focus", JSONArray())
            .put("later", JSONArray())
            .put("settled", JSONArray())
        val mineLayout = JSONObject()
            .put("pinned", JSONArray())
            .put("focus", JSONArray().put(row("my-child", "focus")))
            .put("later", JSONArray())
            .put("settled", JSONArray())
        val view = StatusViewJson.statusView(JSONObject().put("mine", mineLayout).put("team", teamLayout).put("parents", JSONObject().put("my-child", "team-pin")))
        val data = CatalogSnapshot(1, listOf(CatalogProject("p", "m", "Lody", "/l")), listOf(teammatePinned, myChild), listOf("m"), statusView = view)
        val timeIds = ChatListModel.home(data, HomeGrouping.Time, owner = "me", today = LocalDate.parse("2026-11-01"), zone = ZoneOffset.UTC).flatMap { it.chats }.map { it.id }
        assertEquals(listOf("my-child"), timeIds)
    }

    @Test fun withoutALayoutStatusFallsBackToTimeAndNeverClassifiesNatively() {
        val sections = home(HomeGrouping.Status, view = null)
        assertEquals("pinned", sections.first().id)
        assertTrue(sections.drop(1).all { it.header is HomeSection.Header.Bucket })
        assertTrue(sections.flatMap { it.chats }.all { it.tier == null })
    }

    @Test fun layoutAndSessionFieldsSurviveTheCatalogCache() {
        val view = snapshot().statusView!!
        assertEquals(mapOf("kid" to "old"), view.parents)
        assertTrue(view.team.focus.first { it.id == "new" }.idle)
        assertEquals(view, StatusViewJson.statusView(JSONObject(StatusViewJson.putStatusView(view).toString())))
        assertEquals(listOf(PinSection("maint", "Maintenance", "a0")), StatusViewJson.pinSections(JSONArray(StatusViewJson.putPinSections(snapshot().pinSections).toString())))
        val meta = session("x", 1).copy(orderKey = "a1", pinSectionId = "maint", snoozedUntil = 5, settledAt = 6, focusRestoredAt = 7)
        assertEquals(meta, CatalogJson.session(session("x", 1), JSONObject(CatalogJson.putSession(meta).toString())).copy(lastMessageAt = 1))
        // A malformed layout drops to null instead of rejecting the catalog.
        assertNull(StatusViewJson.statusView(JSONObject().put("mine", JSONObject().put("focus", JSONArray().put(JSONObject().put("tier", "focus")))).put("team", JSONObject())))
        assertNull(StatusViewJson.statusView(JSONObject().put("mine", JSONObject().put("focus", JSONArray().put(row("a", "nowhere")))).put("team", JSONObject())))
    }

    @Test fun visibleChildIdsReturnsOnlySamePartitionChildren() {
        val layout = snapshot().statusView!!.team
        assertEquals(listOf("kid"), ChatListModel.visibleChildIds(layout, "old"))
        assertEquals(emptyList<String>(), ChatListModel.visibleChildIds(layout, "kid"))
        assertEquals(emptyList<String>(), ChatListModel.visibleChildIds(layout, "snoozed"))
        assertEquals(emptyList<String>(), ChatListModel.visibleChildIds(null, "old"))
    }

    @Test fun commandsCarryTheSharedPlannerShapes() {
        fun tree(value: Any?): Any? = when (value) {
            is JSONObject -> value.keys().asSequence().associateWith { tree(value.opt(it)) }
            is JSONArray -> (0 until value.length()).map { tree(value.opt(it)) }
            is Number -> value.toLong()
            else -> value
        }
        fun same(expected: String, command: StatusViewCommand) = assertEquals(tree(JSONObject(expected)), tree(StatusViewJson.command(command)))
        same("""{"type":"move","sessionId":"a","to":{"area":"pinned","sectionId":null},"beforeId":"b"}""", StatusViewCommand.Move("a", StatusViewTarget.Pinned(null), "b"))
        same("""{"type":"move","sessionId":"a","to":{"area":"focus"},"beforeId":null}""", StatusViewCommand.Move("a", StatusViewTarget.Focus, null))
        same("""{"type":"snooze","sessionId":"a","until":5,"includeOpened":true}""", StatusViewCommand.Snooze("a", 5, true))
        same("""{"type":"setPinned","sessionId":"a","pinned":false}""", StatusViewCommand.SetPinned("a", false))
        same("""{"type":"moveSection","sectionId":"s","beforeId":null}""", StatusViewCommand.MoveSection("s", null))
        // A parent write is runtime setParentConversation(sessionId, parentConversationId); null detaches.
        assertEquals("""["a","b"]""", StatusViewJson.parentArgs(StatusViewCommand.SetParent("a", "b")).toString())
        assertEquals("""["a",null]""", StatusViewJson.parentArgs(StatusViewCommand.SetParent("a", null)).toString())
        assertEquals(listOf("tomorrowMorning"), StatusViewJson.presets(JSONObject("""{"nowMs":1,"presets":[{"id":"tomorrowMorning","until":9,"countdown":"9h"},{"id":"bad"},{"until":3}]}""")).map { it.id })
    }

    @Test fun openingAConversationOwesReceiptsAsTheSharedUnreadRuleReadsThem() {
        val data = snapshot()
        val now = 10_000L
        assertEquals(listOf(ChatListModel.ReadReceipt("new", 8L)), ChatListModel.readReceipts(data, "new", now))
        // A woken conversation is read up to its wake-up time (its expired snooze, on the server clock).
        assertEquals(listOf(ChatListModel.ReadReceipt("woke", 9_000L)), ChatListModel.readReceipts(data, "woke", now))
        // Before the wake-up the snooze is not unread yet: only the last message counts.
        assertEquals(emptyList<ChatListModel.ReadReceipt>(), ChatListModel.readReceipts(data, "woke", 8_999))
        val read = data.copy(sessions = data.sessions.map { if (it.id == "new") it.copy(lastReadAt = 8) else it })
        assertEquals(emptyList<ChatListModel.ReadReceipt>(), ChatListModel.readReceipts(read, "new", now))
        assertEquals(emptyList<ChatListModel.ReadReceipt>(), ChatListModel.readReceipts(data, null, now))
        // A chat without messages owes nothing: its creation time is no read receipt.
        val fresh = data.copy(sessions = data.sessions + session("fresh", 0).copy(lastMessageAt = null))
        assertEquals(emptyList<ChatListModel.ReadReceipt>(), ChatListModel.readReceipts(fresh, "fresh", now))
        // Viewing a Tab of a woken conversation also clears the conversation's wake-up, not its messages.
        val wokenRoot = data.copy(sessions = data.sessions.map { if (it.id == "old") it.copy(snoozedUntil = 9_500, lastReadAt = 2) else it })
        assertEquals(listOf(ChatListModel.ReadReceipt("tab", 9L), ChatListModel.ReadReceipt("old", 9_500L)), ChatListModel.readReceipts(wokenRoot, "tab", now))
        assertEquals(listOf(ChatListModel.ReadReceipt("tab", 9L)), ChatListModel.readReceipts(data, "tab", now))
        // Opening a read conversation with an unseen failed latest turn still acknowledges the failure.
        val readFailed = read.copy(sessions = read.sessions.map {
            if (it.id == "new") it.copy(lastHandledUserMsgId = "fail-1", lastFailedUserMsgId = "fail-1") else it
        })
        assertEquals(listOf(ChatListModel.ReadReceipt("new", null, "fail-1")), ChatListModel.readReceipts(readFailed, "new", now))
    }

    @Test fun anOpenTabsUnreadOutputIsNotClearedByTheRootsLayoutRow() {
        // The layout says "old" is read; its open Tab has unread output.
        val tab = session("tab", 9).copy(parentSessionId = "old", lastReadAt = 1)
        val data = snapshot().let { it.copy(sessions = it.sessions.map { s -> if (s.id == "tab") tab else s }) }
        val old = ChatListModel.home(data, HomeGrouping.Status).flatMap { it.chats }.first { it.id == "old" }
        assertEquals(ChatAttention.Unread, old.attention)
        val closed = data.copy(sessions = data.sessions.map { if (it.id == "tab") tab.copy(isTabClosed = true) else it })
        assertNull(ChatListModel.home(closed, HomeGrouping.Status).flatMap { it.chats }.first { it.id == "old" }.attention)
    }

    @Test fun anEmptyDefaultPinSectionIsNotShownButNamedOnesAre() {
        fun pinned(rows: JSONArray, hidden: Int) = JSONObject(layoutJson.toString()).put("pinned", JSONArray()
            .put(JSONObject().put("sectionId", JSONObject.NULL).put("name", JSONObject.NULL).put("rows", rows).put("hiddenCount", hidden))
            .put(JSONObject().put("sectionId", "maint").put("name", "Maintenance").put("rows", JSONArray()).put("hiddenCount", 0)))
        fun ids(layout: JSONObject) = home(HomeGrouping.Status, StatusViewJson.statusView(JSONObject().put("mine", layout).put("team", layout))).map { it.id }
        assertEquals(listOf("pin-maint", "status-focus", "status-later", "status-settled"), ids(pinned(JSONArray(), 0)))
        // Rows the scope hid keep the default section, which names them.
        assertEquals("pinned", ids(pinned(JSONArray(), 1)).first())
        assertEquals("pinned", ids(pinned(JSONArray().put(row("pin", "pinned")), 0)).first())
    }

    @Test fun aNewChatShowsAtTheTopOfFocusBeforeTheLayoutListsIt() {
        val data = snapshot().let { it.copy(sessions = it.sessions + session("pending", 20).copy(lastMessageAt = null)) }
        val focus = ChatListModel.home(data, HomeGrouping.Status).first { it.id == "status-focus" }
        assertEquals("pending", focus.chats.first().id)
        assertFalse(focus.chats.first().canManage)
        // Pinned ones may be waiting for their section to be read, so they stay hidden; so do others' chats in My tasks.
        val pinned = snapshot().let { it.copy(sessions = it.sessions + session("pending", 20).copy(pinned = true)) }
        assertFalse(ChatListModel.home(pinned, HomeGrouping.Status).flatMap { it.chats }.any { it.id == "pending" })
        // Only the optimistic placement is native: several unlisted chats keep the catalog's order
        // (newest creation first), never re-sorted by activity; a sub-conversation waits for the layout.
        val several = snapshot().let { it.copy(sessions = listOf(session("second", 5).copy(lastMessageAt = 1), session("first", 30)) + it.sessions + session("sub", 40)) }
            .let { it.copy(statusView = it.statusView!!.copy(parents = it.statusView!!.parents.orEmpty() + ("sub" to "old"))) }
        assertEquals(listOf("second", "first", "old"), ChatListModel.home(several, HomeGrouping.Status).first { it.id == "status-focus" }.chats.take(3).map { it.id })
        val others = snapshot().let { it.copy(sessions = it.sessions + session("pending", 20).copy(userId = "someone")) }
        assertFalse(ChatListModel.home(others, HomeGrouping.Status, owner = "me").flatMap { it.chats }.any { it.id == "pending" })
    }

    @Test fun statusActionsCarryTheWholeOpenedTreeAndUndoRestoresEachSession() {
        val sessions = listOf(
            session("root", 1), session("child", 2).copy(openedBySessionId = "root", snoozedUntil = 50_000),
            session("grandchild", 3).copy(openedBySessionId = "child", settledAt = 4), session("gone", 4).copy(openedBySessionId = "root", archived = true),
            session("tab", 5).copy(parentSessionId = "root"),
        )
        // The tree follows the runtime's parents at any depth and in any tier; archived rows and Tabs never follow.
        val parents = mapOf("child" to "root", "grandchild" to "child", "gone" to "root")
        assertEquals(listOf("child", "grandchild"), ChatListModel.openedTree(sessions, parents, "root").map { it.id })
        // A conversation re-parented elsewhere no longer follows its opener.
        assertEquals(emptyList<String>(), ChatListModel.openedTree(sessions, parents + ("child" to "gone"), "root").map { it.id })
        val undo = ChatListModel.restore(sessions, listOf("root", "child", "grandchild"), StatusTier.Focus, now = 10_000)
        assertEquals(listOf(StatusViewCommand.MoveToFocus("root", false), StatusViewCommand.Snooze("child", 50_000, false), StatusViewCommand.Settle("grandchild", false)), undo)
        // A snooze that expired since is restored as Focus, never as a past wake-up the runtime would refuse.
        assertEquals(listOf(StatusViewCommand.MoveToFocus("child", false)), ChatListModel.restore(sessions, listOf("child"), StatusTier.Later, now = 60_000))
        // A root that was Settled by inactivity alone is settled again.
        assertEquals(listOf(StatusViewCommand.Settle("root", false)), ChatListModel.restore(sessions, listOf("root"), StatusTier.Settled, now = 10_000))
    }

    @Test fun laterCountdownsMatchTheSharedFormatter() {
        val minute = 60_000L; val hour = 60 * minute; val day = 24 * hour
        // Expected values from the shared formatSnoozeCountdown (see runtime/test/status-view.test.mjs).
        val cases = listOf(
            0L to null, 30_000L to Countdown.Soon, minute to Countdown.Minutes(1), minute + 1 to Countdown.Minutes(2),
            59 * minute to Countdown.Minutes(59), (59.5 * minute).toLong() to Countdown.Hours(1), hour to Countdown.Hours(1),
            hour + 1 to Countdown.Hours(2), 3 * hour to Countdown.Hours(3), (23.5 * hour).toLong() to Countdown.Days(1),
            (2.4 * day).toLong() to Countdown.Days(2), (2.6 * day).toLong() to Countdown.Days(3),
        )
        for ((left, expected) in cases) assertEquals("left=$left", expected, Countdown.of(1_000_000_000L + left, 1_000_000_000L))
    }

    @Test fun theStatusClockFollowsTheLatestLiveLayout() {
        app.lody.android.runtime.StatusClock.reset()
        assertEquals(1_000L, app.lody.android.runtime.StatusClock.now(1_000))
        app.lody.android.runtime.StatusClock.observe(nowMs = 5_000, receivedAt = 4_000)
        assertEquals(2_000L, app.lody.android.runtime.StatusClock.now(1_000))
        // A layout without a clock instant (older runtime) leaves it alone.
        app.lody.android.runtime.StatusClock.observe(nowMs = 0, receivedAt = 9_000)
        assertEquals(2_000L, app.lody.android.runtime.StatusClock.now(1_000))
        app.lody.android.runtime.StatusClock.reset()
    }

    @Test fun onlyTheExactServerTimeReadLeavesTheStreamGateway() {
        val worker = "https://api.example.org"
        assertTrue(app.lody.android.cloud.ServerTimeAccess.allows("https://api.example.org/api/time", "GET", worker))
        assertTrue(app.lody.android.cloud.ServerTimeAccess.allows("https://api.example.org/api/time", "GET", "$worker/"))
        for (url in listOf("https://api.example.org/api/time?x=1", "https://api.example.org/api/times", "https://evil.example.org/api/time", "https://api.example.org/api/other"))
            assertFalse(url, app.lody.android.cloud.ServerTimeAccess.allows(url, "GET", worker))
        assertFalse(app.lody.android.cloud.ServerTimeAccess.allows("https://api.example.org/api/time", "POST", worker))
        assertFalse(app.lody.android.cloud.ServerTimeAccess.allows("http://api.example.org/api/time", "GET", "http://api.example.org"))
    }

    @Test fun aRowItsParentPlacesHasNoPlaceOfItsOwn() {
        fun kid(id: String, tier: StatusTier) = app.lody.android.runtime.StatusViewRow(id, tier, canManage = true, canPrefer = true, followsParent = true)
        val parent = app.lody.android.runtime.StatusViewRow("old", StatusTier.Pinned, listOf(kid("kid", StatusTier.Pinned)), canManage = true, canPrefer = true)
        val layout = app.lody.android.runtime.StatusViewLayout(
            pinned = listOf(app.lody.android.runtime.StatusViewPinGroup(null, null, listOf(parent))),
            settled = listOf(kid("done", StatusTier.Settled).copy(placeholderParentId = "old")),
        )
        // Both fields survive the catalog cache.
        assertEquals(layout, StatusViewJson.layout(StatusViewJson.putLayout(layout)))

        val sessions = listOf(session("old", 3), session("kid", 2).copy(pinned = true, snoozedUntil = 50_000), session("done", 1).copy(settledAt = 4))
        val snapshot = snapshot(StatusView(layout, layout, nowMs = 1_000, parents = mapOf("kid" to "old", "done" to "old"))).copy(sessions = sessions)
        for (grouping in HomeGrouping.entries) {
            val chat = ChatListModel.home(snapshot, grouping, today = java.time.LocalDate.of(2026, 11, 2), zone = java.time.ZoneOffset.UTC).flatMap { it.chats }.single { it.id == "kid" }
            assertEquals("old", chat.nestedUnder)
            // Its own stored pin and pin placement are not offered or shown.
            assertFalse(chat.pinned || chat.canPrefer)
            assertFalse(StatusMoves.allowed(chat, StatusViewTarget.Focus) || StatusMoves.allowed(chat, StatusViewTarget.Pinned(null)))
            assertTrue(chat.canManage)
        }

        val follows = ChatListModel.following(layout)
        assertEquals(setOf("kid"), follows)
        // Later and Move to Focus ask only about what does not come along anyway; Settle asks about the visible child.
        val target = StatusTarget("old", StatusTier.Pinned, listOf("kid", "done"), visibleOpened = listOf("kid"), follows = follows)
        assertEquals(emptyList<String>(), target.asked(StatusActions.Kind.Later))
        assertEquals(listOf("done"), target.asked(StatusActions.Kind.Focus))
        assertEquals(listOf("kid"), target.asked(StatusActions.Kind.Settle))
        // It leaves Settled for its parent, and has no Move to Focus elsewhere.
        assertFalse(StatusTarget("kid", StatusTier.Later, follows = follows).canMoveToFocus)
        assertTrue(StatusTarget("done", StatusTier.Settled, follows = follows).canMoveToFocus)
        // Undo of its Settle takes it out of Settled only, whatever its own stored snooze or pin says.
        assertEquals(listOf(StatusViewCommand.MoveToFocus("kid", false)),
            ChatListModel.restore(sessions, listOf("kid"), StatusTier.Pinned, now = 10_000, pins = ChatListModel.pinPlaces(layout), follows = follows))
    }

    @Test fun runtimeFixtureRendersInLayoutOrderForBothScopes() {
        val fixtures = JSONObject(java.io.File(System.getProperty("runtime.fixtures")).readText())
        val event = app.lody.android.runtime.RuntimeProtocol.event(fixtures.getJSONObject("catalogStatusView")) as app.lody.android.runtime.RuntimeEvent.CatalogUpdated
        val catalog = event.snapshot
        fun ids(owner: String?) = ChatListModel.home(catalog, HomeGrouping.Status, owner).associate { section -> section.id to section.chats.map { it.id } }
        assertEquals(
            mapOf("pinned" to listOf("session-1"), "pin-section-a" to listOf("session-2"), "status-focus" to listOf("session-4", "session-5", "session-6", "session-8"),
                "status-later" to listOf("session-3"), "status-settled" to listOf("session-7")),
            ids(null),
        )
        assertEquals(listOf("session-4", "session-5", "session-6"), ids("user-1")["status-focus"])
        assertEquals(1, ChatListModel.home(catalog, HomeGrouping.Status, "user-1").first { it.id == "pin-section-a" }.hiddenCount)
        assertEquals(listOf(PinSection("section-a", "Release", "80")), catalog.pinSections)
        assertTrue(catalog.statusView!!.sectionsLoaded && catalog.statusView!!.team.canManageSections)
    }

    @Test fun onlyAKnownRoleWithoutWriteAccessMakesTheWorkspaceReadOnly() {
        fun readOnly(role: String?) = app.lody.android.auth.WorkspaceMember("u", "U", role = role).readOnly
        assertTrue(readOnly("viewer"))
        assertTrue(readOnly("guest, viewer"))
        assertFalse(readOnly("member"))
        assertFalse(readOnly("viewer,admin"))
        assertFalse(readOnly("Owner"))
        // Unknown or unread roles keep writes offered; the server still enforces them.
        assertFalse(readOnly(null))
        assertFalse(readOnly(" "))
    }

    private fun slots() = StatusMoves.slots(home(HomeGrouping.Status).map { it.copy(collapsed = false) })

    private fun moved(id: String, target: String): List<ListSlot> {
        val reordered = StatusMoves.swap(slots(), ListSlot.rowKey(id), target)
        return StatusMoves.belowHeader(reordered, id, target)
    }

    @Test fun dragsBecomeMovesNamingTheRowLandedBefore() {
        val original = slots()
        // Reorder inside Focus: "new" over "old" lands in front of it.
        assertEquals(StatusViewCommand.Move("new", StatusViewTarget.Focus, "old"), StatusMoves.drop(moved("new", ListSlot.rowKey("old")), original, "new"))
        assertEquals(StatusViewCommand.Move("old", StatusViewTarget.Pinned("maint"), null),
            StatusMoves.drop(moved("old", "header/pin-maint"), original, "old"))
        assertEquals(StatusViewCommand.Move("snoozed", StatusViewTarget.Focus, "old"),
            StatusMoves.drop(moved("snoozed", "header/status-focus"), original, "snoozed"))
        // Later has no manual order; a drop there or back in place changes nothing.
        assertNull(StatusMoves.drop(moved("new", ListSlot.rowKey("snoozed")), original, "new"))
        assertNull(StatusMoves.drop(original, original, "new"))
        // Headers never move.
        assertEquals(original, StatusMoves.swap(original, "header/status-focus", ListSlot.rowKey("new")))
    }

    @Test fun childRowsAreTheirOwnSlotsAndDragAlone() {
        val original = slots()
        // Each child is its own slot right after its opener, so it can be dragged on its own.
        val focus = original.dropWhile { it.key != "header/status-focus" }.drop(1).takeWhile { it !is ListSlot.Header }
        assertEquals(listOf("row/old", "row/kid", "row/woke", "row/new"), focus.map { it.key })
        // A child dropped into a pin section is moved there itself, in front of that section's root.
        assertEquals(StatusViewCommand.Move("kid", StatusViewTarget.Pinned(null), "pin"),
            StatusMoves.drop(moved("kid", "header/pinned"), original, "kid"))
        // Shuffled within its own family it changes nothing (children have no manual order).
        assertNull(StatusMoves.drop(original, original, "kid"))
        // A drop names the next top-level row, never a child, as the row it lands in front of.
        assertEquals(StatusViewCommand.Move("new", StatusViewTarget.Focus, "woke"),
            StatusMoves.drop(moved("new", ListSlot.rowKey("kid")), original, "new"))
    }

    @Test fun aDraggedOpenerLiftsItsChildrenWhileMoving() {
        val original = slots()
        val lifted = StatusMoves.lift(original, "old")
        assertFalse(lifted.any { it.key == "row/kid" })
        val dropped = StatusMoves.swap(lifted, ListSlot.rowKey("old"), ListSlot.rowKey("new"))
        assertEquals(StatusViewCommand.Move("old", StatusViewTarget.Focus, null), StatusMoves.drop(dropped, original, "old"))
    }

    @Test fun theFirstHeaderAcceptsRowsAtTheTopOfItsSection() {
        val original = slots()
        assertTrue(StatusMoves.swap(original, ListSlot.rowKey("pin"), "header/pinned") === original)
        assertEquals(StatusViewCommand.Move("new", StatusViewTarget.Pinned(null), "pin"),
            StatusMoves.drop(moved("new", "header/pinned"), original, "new"))
    }

    @Test fun anEmptyFocusOffersALandingSlotThatFollowsItsRows() {
        val empty = JSONObject(layoutJson.toString()).put("focus", JSONArray())
        // Only sessions the layout lists, so none shows as a not-yet-read-back new chat.
        val data = snapshot(StatusViewJson.statusView(JSONObject().put("mine", empty).put("team", empty))).let { it.copy(sessions = it.sessions.filter { s -> s.id in setOf("pin", "snoozed") }) }
        val sections = ChatListModel.home(data, HomeGrouping.Status, today = LocalDate.parse("2026-11-01"), zone = ZoneOffset.UTC).map { it.copy(collapsed = false) }
        val original = StatusMoves.slots(sections)
        assertTrue(original.any { it is ListSlot.Gap })
        // A Later row dragged onto the gap lands in Focus, and the gap leaves.
        val moved = StatusMoves.settle(StatusMoves.swap(original, ListSlot.rowKey("snoozed"), "gap/status-focus"))
        assertFalse(moved.any { it is ListSlot.Gap })
        assertEquals(StatusViewCommand.Move("snoozed", StatusViewTarget.Focus, null), StatusMoves.drop(moved, original, "snoozed"))
        // Dragged on into Later again, the gap comes back.
        assertTrue(StatusMoves.settle(StatusMoves.swap(moved, ListSlot.rowKey("snoozed"), "header/status-later")).any { it is ListSlot.Gap })
    }

    @Test fun aDropUnderACollapsedSectionHeaderLandsAtItsTop() {
        val withRows = JSONObject(layoutJson.toString()).put("pinned", JSONArray()
            .put(JSONObject().put("sectionId", JSONObject.NULL).put("name", JSONObject.NULL).put("rows", JSONArray().put(row("pin", "pinned"))).put("hiddenCount", 0)))
        val sections = home(HomeGrouping.Status, StatusViewJson.statusView(JSONObject().put("mine", withRows).put("team", withRows)))
            .map { it.copy(collapsed = it.id == "pinned") }
        val original = StatusMoves.slots(sections)
        val moved = StatusMoves.belowHeader(original, "new", "header/pinned")
        assertEquals(StatusViewCommand.Move("new", StatusViewTarget.Pinned(null), "pin"), StatusMoves.drop(moved, original, "new"))
    }

    @Test fun aCancelledGestureNeverWritesAndAMovedPressIsNoMenu() {
        val move = StatusViewCommand.Move("a", StatusViewTarget.Focus, null)
        assertEquals(StatusMoves.Release.Revert, StatusMoves.release(ended = false, swapped = true, travelled = 200f, slop = 8f, command = move))
        assertEquals(StatusMoves.Release.Revert, StatusMoves.release(ended = false, swapped = false, travelled = 0f, slop = 8f, command = null))
        assertEquals(StatusMoves.Release.Menu, StatusMoves.release(ended = true, swapped = false, travelled = 3f, slop = 8f, command = null))
        assertEquals(StatusMoves.Release.Revert, StatusMoves.release(ended = true, swapped = false, travelled = 40f, slop = 8f, command = null))
        assertEquals(StatusMoves.Release.Commit, StatusMoves.release(ended = true, swapped = true, travelled = 40f, slop = 8f, command = move))
    }

    @Test fun movesRespectTheRowsPermissions() {
        val original = slots()
        val readOnly = original.map { if (it is ListSlot.Row && it.chat.id == "new") it.copy(chat = it.chat.copy(canPrefer = false, canManage = false)) else it }
        assertNull(StatusMoves.drop(StatusMoves.swap(readOnly, ListSlot.rowKey("new"), ListSlot.rowKey("old")), readOnly, "new"))
        assertNull(StatusMoves.drop(StatusMoves.swap(readOnly, ListSlot.rowKey("new"), "header/status-focus"), readOnly, "new"))
    }

    @Test fun menuAndAccessibilityMovesMatchDragOutcomes() {
        val focus = home(HomeGrouping.Status).first { it.id == "status-focus" }
        val chat = { id: String -> focus.chats.first { it.id == id } }
        assertEquals(StatusViewCommand.Move("new", StatusViewTarget.Focus, "old"), StatusMoves.toTop(focus, chat("new")))
        assertNull(StatusMoves.toTop(focus, chat("old")))
        assertEquals(StatusViewCommand.Move("woke", StatusViewTarget.Focus, "old"), StatusMoves.by(focus, chat("woke"), -1))
        assertEquals(StatusViewCommand.Move("woke", StatusViewTarget.Focus, null), StatusMoves.by(focus, chat("woke"), 1))
        assertEquals(StatusViewCommand.Move("old", StatusViewTarget.Focus, "new"), StatusMoves.by(focus, chat("old"), 1))
        assertNull(StatusMoves.by(focus, chat("new"), 1))
        val later = home(HomeGrouping.Status).first { it.id == "status-later" }
        assertNull(StatusMoves.by(later, later.chats.single(), -1))
        val sections = home(HomeGrouping.Status)
        assertEquals(StatusViewCommand.Move("new", StatusViewTarget.Pinned(null), "pin"), StatusMoves.toSection(sections, chat("new"), null))
        assertEquals(StatusViewCommand.Move("new", StatusViewTarget.Pinned("maint"), null), StatusMoves.toSection(sections, chat("new"), "maint"))
    }

    @Test fun sectionsMoveAmongUserSectionsOnly() {
        val order = listOf("a", "b", "c")
        assertEquals(StatusViewCommand.MoveSection("b", "a"), StatusMoves.section(order, "b", -1))
        assertEquals(StatusViewCommand.MoveSection("b", null), StatusMoves.section(order, "b", 1))
        assertEquals(StatusViewCommand.MoveSection("a", "c"), StatusMoves.section(order, "a", 1))
        assertNull(StatusMoves.section(order, "a", -1))
        assertNull(StatusMoves.section(order, "c", 1))
    }

    @Test fun previewTailExtractsNewestDisplayableItemsInChronologicalOrder() {
        val messages = listOf(
            app.lody.android.runtime.SessionMessage("u1", "user", "First prompt", false),
            app.lody.android.runtime.SessionMessage(
                "a1",
                "assistant",
                "",
                false,
                items = listOf(
                    app.lody.android.runtime.TurnItem.Thought("th1", "Checking list layout"),
                    app.lody.android.runtime.TurnItem.Tool("t1", "edit", "completed", "Edit ChatListScreen.kt", path = "ChatListScreen.kt"),
                    app.lody.android.runtime.TurnItem.Text("tx1", "Updated the long-press menu."),
                ),
            ),
            app.lody.android.runtime.SessionMessage("u2", "user", "   ", false),
            app.lody.android.runtime.SessionMessage("u3", "user", "Looks good!", false),
            app.lody.android.runtime.SessionMessage("a2", "assistant", "Ready to ship.", false),
        )
        val snap = app.lody.android.runtime.SessionSnapshot("s1", "live", messages)
        val tail = SessionPreviewTail.extract(snap, limit = 3)
        assertEquals(3, tail.size)
        assertEquals(PreviewTailItem.Assistant("a1:tx1", "Updated the long-press menu."), tail[0])
        assertEquals(PreviewTailItem.User("u3:user", "Looks good!"), tail[1])
        assertEquals(PreviewTailItem.Assistant("a2:text", "Ready to ship."), tail[2])
        assertEquals(emptyList<PreviewTailItem>(), SessionPreviewTail.extract(null))
    }
}
