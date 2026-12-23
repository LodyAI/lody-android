package app.lody.android.today

import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.RuntimeEvent
import app.lody.android.runtime.RuntimeProtocol
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.ScopedRuntimeEvent
import app.lody.android.runtime.StatusTier
import app.lody.android.runtime.StatusView
import app.lody.android.runtime.StatusViewLayout
import app.lody.android.runtime.StatusViewRow
import app.lody.android.runtime.TodayJson
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class TodayTests {
    // MARK: - Date & Deep Link

    @Test
    fun dateValidationOffsetAndEncoding() {
        assertTrue(TodayDateHelper.isValidDate("2026-11-30"))
        assertTrue(TodayDateHelper.isValidDate("2024-02-29"))
        assertFalse(TodayDateHelper.isValidDate("2025-02-29"))
        assertFalse(TodayDateHelper.isValidDate("2026-11-3"))
        assertFalse(TodayDateHelper.isValidDate("not-a-date"))

        assertEquals("2026-12-01", TodayDateHelper.offset("2026-11-30", 1))
        assertEquals("2026-11-29", TodayDateHelper.offset("2026-11-30", -1))
        assertEquals("local%3Aabc", TodayDateHelper.encodeURIComponent("local:abc"))
        assertEquals("u_1-a.b~c", TodayDateHelper.encodeURIComponent("u_1-a.b~c"))
    }

    @Test
    fun canonicalDeepLinkParsesValidLinksAndRejectsMalformedOnes() {
        val withWs = TodayDateHelper.parseDeepLink("lody://today/local%3Aabc/2026-11-30?workspace=ws-42")
        assertEquals(TodayDeepLink(workspaceId = "ws-42", ownerUserId = "local:abc", date = "2026-11-30"), withWs)

        val roundTrip = TodayDateHelper.parseDeepLink(TodayDateHelper.buildLink("ws-1", "user-1", "2026-01-05"))
        assertEquals(TodayDeepLink(workspaceId = "ws-1", ownerUserId = "user-1", date = "2026-01-05"), roundTrip)

        for (bad in listOf(
            "https://lody.ai/today/u1/2026-11-30?workspace=ws-1",
            "lody://session/s1?workspace=ws-1",
            "lody://today/user-1/2026-01-05",
            "lody://today/u1?workspace=ws-1",
            "lody://today/u1/2026-11-30/extra?workspace=ws-1",
            "lody://today/u1/2025-02-29?workspace=ws-1",
            "lody://today//2026-11-30?workspace=ws-1",
            "lody://today/local%3aabc/2026-11-30?workspace=ws-1",
            "lody://today/u1/2026-11-30?workspace=ws-1&extra=1",
        )) {
            assertNull(bad, TodayDateHelper.parseDeepLink(bad))
        }
    }

    @Test
    fun todayLinksWithFocusOpenTheNodeFromLodyAndWebAddresses() {
        assertEquals(
            TodayDeepLink("ws-1", "u1", "2026-12-17", focusNodeId = "3@7"),
            TodayDateHelper.parseDeepLink("lody://today/u1/2026-12-17?workspace=ws-1&focus=3%407"),
        )
        assertEquals(
            TodayDeepLink("ws_1", "u1", "2026-12-17", focusNodeId = "3@7"),
            TodayDateHelper.parseDeepLink("https://lody.ai/team/today?member=u1&date=2026-12-17&workspace=ws_1&focus=3%407"),
        )
        assertEquals(
            TodayDeepLink("ws_1", "u1", "2026-12-17"),
            TodayDateHelper.parseDeepLink("https://app.lody.ai/team/today?member=u1&date=2026-12-17&workspace=ws_1"),
        )
        for (bad in listOf(
            "lody://today/u1/2026-12-17?workspace=ws-1&focus=abc",
            "lody://today/u1/2026-12-17?workspace=ws-1&focus=3%407&focus=4%407",
            "https://evil.example/team/today?member=u1&date=2026-12-17&workspace=ws_1",
            "https://lody.ai.evil.example/team/today?member=u1&date=2026-12-17&workspace=ws_1",
            "http://lody.ai/team/today?member=u1&date=2026-12-17&workspace=ws_1",
            "https://user@lody.ai/team/today?member=u1&date=2026-12-17&workspace=ws_1",
            "https://lody.ai/team/today?member=u1&date=2026-12-17&workspace=ws_1#x",
            "https://lody.ai/team/today?member=u1&date=2026-12-17&workspace=ws_1&slug=team",
            "https://lody.ai/team/today?member=u1&date=2026-12-17",
            "https://lody.ai/team/sessions?member=u1&date=2026-12-17&workspace=ws_1",
        )) {
            assertNull(bad, TodayDateHelper.parseDeepLink(bad))
        }
    }

    // MARK: - Rich nodes

    @Test
    fun gfmTablesParseEscapesBreaksAlignmentAndRaggedRows() {
        val table = TodayGfmTable.parse(
            "| Name | Pipe \\| cell | Notes |\n|:--|:-:|--:|\n| a | b<br>c |\n| d | e | f | extra |",
        )!!
        assertEquals(listOf("Name", "Pipe | cell", "Notes"), table.header)
        assertEquals(listOf(TodayTableAlign.Start, TodayTableAlign.Center, TodayTableAlign.End), table.alignments)
        assertEquals(listOf(listOf("a", "b\nc", ""), listOf("d", "e", "f")), table.rows)

        assertNull(TodayGfmTable.parse("just text"))
        assertNull(TodayGfmTable.parse("| a | b |\n| not | delimiter |"))
        assertNull(TodayGfmTable.parse("| a | b |\n|---|"))
    }

    @Test
    fun codeBlocksFoldBeyondTwentyLinesAndKeepShortCodeWhole() {
        val long = (1..25).joinToString("\n") { "line $it" }
        assertTrue(TodayCodeBlock.isFoldable(long))
        assertEquals((1..20).joinToString("\n") { "line $it" }, TodayCodeBlock.visibleText(long, expanded = false))
        assertEquals(long, TodayCodeBlock.visibleText(long, expanded = true))

        val short = (1..20).joinToString("\n") { "line $it" }
        assertFalse(TodayCodeBlock.isFoldable(short))
        assertEquals(short, TodayCodeBlock.visibleText(short, expanded = false))
        assertNull(TodayCodeBlock.languageLabel(""))
        assertEquals("kotlin", TodayCodeBlock.languageLabel("kotlin"))
    }

    @Test
    fun backspaceAtStartClearsAToDoBeforeMerging() {
        val plain = TodayNodeRow("n1", null, 0, "b", emptyList(), false, false, 0)
        assertEquals(
            TodayCommandInput.SetTodo(listOf("n1"), "none"),
            todayBackspaceAtStartCommand(plain.copy(todo = TodayTodo.Todo), within = "root"),
        )
        assertEquals(
            TodayCommandInput.SetTodo(listOf("n1"), "none"),
            todayBackspaceAtStartCommand(plain.copy(todo = TodayTodo.Done)),
        )
        assertEquals(
            TodayCommandInput.MergeWithPrevious("n1", within = "root"),
            todayBackspaceAtStartCommand(plain, within = "root"),
        )
        assertEquals("none", TodayJson.encodeCommand(TodayCommandInput.SetTodo(listOf("n1"), "none")).getString("state"))
    }

    @Test
    fun tallImagesDecodeWithinThePixelBudgetAndSharpImagesStayFull() {
        // A 1200x20000 screenshot shown 1080 px wide: full width would be 24 MP, over the budget.
        val tall = todayImageSampleSize(1200, 20_000, targetWidth = 1080, maxPixels = 12_000_000)
        assertEquals(2, tall)
        assertTrue((1200L / tall) * (20_000L / tall) <= 12_000_000)
        // A photo far wider than the column is sampled down, but never below the target width.
        assertEquals(4, todayImageSampleSize(4800, 3200, targetWidth = 1080, maxPixels = 12_000_000))
        assertEquals(1, todayImageSampleSize(800, 600, targetWidth = 1080, maxPixels = 12_000_000))
    }

    @Test
    fun imagesOnOtherMachinesShowPlaceholdersAndEncryptedOnesResolve() {
        val cloud = TodayImageRef("ta_1", TodayImageTransport.Cloud, null, "image/png", 1, 10, 10, null, null, null, encrypted = false)
        assertNull(cloud.unavailableReason)
        // today_resolve_image decrypts encrypted images, so they load like any cloud image.
        assertNull(cloud.copy(encrypted = true).unavailableReason)
        assertEquals(
            TodayImageUnavailable.OtherMachine,
            cloud.copy(transport = TodayImageTransport.Local, machineId = "m1").unavailableReason,
        )
    }

    @Test
    fun tablesRenderFromTheirStructureAndFallBackToTheGfmText() {
        val gfm = "| A | B |\n|---|--:|\n| 1 | 2 |"
        val base = TodayNodeRow("1@1", null, 0, gfm, emptyList(), false, false, 0, kind = TodayNodeKind.Table)
        assertEquals(TodayGfmTable.parse(gfm), todayTableOf(base))
        val structured = TodayGfmTable(listOf("X"), listOf(TodayTableAlign.Center), listOf(listOf("y")))
        assertEquals(structured, todayTableOf(base.copy(table = structured)))
        assertNull(todayTableOf(base.copy(kind = TodayNodeKind.Text, table = structured)))
    }

    @Test
    fun thumbHashPixelsConvertFromRgbaBytesToArgbInts() {
        val rgba = byteArrayOf(0x10, 0x20, 0x30, 0xFF.toByte(), 0xFF.toByte(), 0x00, 0x80.toByte(), 0x40)
        val argb = todayRgbaToArgb(rgba)
        assertEquals(listOf(0xFF102030.toInt(), 0x40FF0080), argb.toList())
    }

    @Test
    fun copyLinkLabelsReplaceMentionsWithTheirTitles() {
        val text = "Review \uFFFC with \uFFFC"
        val mentions = listOf(TodayMentionRef(7, "session", "s1"), TodayMentionRef(14, "member", "u2"))
        val label = todayPlainLabel(text, mentions) { if (it.kind == "session") "Fix login" else "@Ana" }
        assertEquals("Review Fix login with @Ana", label)
    }

    // MARK: - Indent Metrics & Drag Drop Plan

    @Test
    fun indentMetricsKeepNonOverlappingTargetsAndClampDepth() {
        for (depth in 0..5) {
            val origin = TodayIndentMetrics.rowOriginXDp(depth)
            assertTrue(origin >= 16f)
            val (treeMin, treeWidth) = TodayIndentMetrics.treeHitRangeDp(depth)
            val (todoMin, todoWidth) = TodayIndentMetrics.todoHitRangeDp(depth)
            assertTrue("Tree and todo hit targets must not overlap at depth $depth", treeMin + treeWidth <= todoMin)
            assertTrue("Todo hit target ends at text leading edge", todoMin + todoWidth <= TodayIndentMetrics.textLeadingXDp(depth, hasTodo = true))
            assertEquals(depth, TodayIndentMetrics.depthForLeadingXDp(origin, maxDepth = 6))
        }
        assertEquals(0, TodayIndentMetrics.depthForLeadingXDp(-50f, maxDepth = 4))
        assertEquals(3, TodayIndentMetrics.depthForLeadingXDp(999f, maxDepth = 3))
    }

    @Test
    fun dragDropPlanComputesRootNestedAndClampedDropTargets() {
        fun row(id: String, parentId: String?, depth: Int, text: String) = TodayNodeRow(
            id = id,
            parentId = parentId,
            depth = depth,
            text = text,
            mentions = emptyList(),
            collapsed = false,
            hasChildren = id == "n1",
            descendantCount = if (id == "n1") 1 else 0,
        )
        val r1 = row("n1", null, 0, "First")
        val r2 = row("n2", "n1", 1, "Child")
        val r3 = row("n3", null, 0, "Second")
        val rows = listOf(r1, r2, r3)
        val bounds = mapOf(
            "n1" to (0f to 40f),
            "n2" to (40f to 80f),
            "n3" to (80f to 120f),
        )

        // Drag r3 above r1 at root X
        val toTop = computeDragDropPlan(rows, bounds, setOf("n3"), pointerXdp = 16f, pointerY = 5f)
        assertNotNull(toTop)
        assertEquals(null, toTop!!.parentId)
        assertEquals(0, toTop.index)
        assertEquals(0, toTop.depth)

        // Drag r3 below r2 indented -> child of n1 at index 1
        val underN1 = computeDragDropPlan(
            rows,
            bounds,
            setOf("n3"),
            pointerXdp = TodayIndentMetrics.rowOriginXDp(1) + 4f,
            pointerY = 110f,
        )
        assertNotNull(underN1)
        assertEquals("n1", underN1!!.parentId)
        assertEquals(1, underN1.index)
        assertEquals(1, underN1.depth)

        // Drag r3 between r1 and r2: below has depth 1, so desiredDepth is clamped to at least 1
        val betweenParentAndChild = computeDragDropPlan(
            rows,
            bounds,
            setOf("n3"),
            pointerXdp = 0f,
            pointerY = 45f,
        )
        assertNotNull(betweenParentAndChild)
        assertEquals("n1", betweenParentAndChild!!.parentId)
        assertEquals(0, betweenParentAndChild.index)
        assertEquals(1, betweenParentAndChild.depth)
    }

    // MARK: - Rich Text Codec & Stream Dates

    @Test
    fun richTextCodecDetectsAsciiAndFullwidthMentionTriggersAndReconcilesMentions() {
        assertEquals(
            TodayRichTextCodec.MentionTrigger(query = "dev", startOffset = 6, length = 4),
            TodayRichTextCodec.detectMentionTrigger("Check @dev", caretOffset = 10),
        )
        assertEquals(
            TodayRichTextCodec.MentionTrigger(query = "alice", startOffset = 0, length = 6),
            TodayRichTextCodec.detectMentionTrigger("＠alice", caretOffset = 6),
        )
        assertNull(TodayRichTextCodec.detectMentionTrigger("@one two", caretOffset = 8))

        val mc = TodayRichTextCodec.MENTION_CHAR
        val m1 = TodayMentionRef(start = 3, kind = "session", id = "s1")
        val m2 = TodayMentionRef(start = 9, kind = "member", id = "u1")
        val oldText = "Hi $mc and $mc!"
        val newText = "Hi  and $mc!"
        val reconciled = TodayRichTextCodec.reconcileMentions(oldText, listOf(m1, m2), newText)
        assertEquals(listOf(TodayMentionRef(start = 8, kind = "member", id = "u1")), reconciled)
    }

    @Test
    fun buildStreamDatesKeepsAnchorNonEmptyAndSyncingDatesWhileSkippingLiveEmptyPages() {
        fun page(date: String, empty: Boolean, sync: TodaySyncStatus) = TodayPageModel(
            workspaceId = "ws-1",
            userId = "u-1",
            date = date,
            visible = if (empty) emptyList() else listOf(
                TodayNodeRow("n1", null, 0, "Work", emptyList(), false, false, 0),
            ),
            isEmpty = empty,
            canUndo = false,
            canRedo = false,
            syncState = sync,
            revision = 1,
        )
        val anchor = "2026-11-30"
        val pages = mapOf(
            "2026-11-30" to page("2026-11-30", empty = true, sync = TodaySyncStatus.Live),
            "2026-11-29" to page("2026-11-29", empty = true, sync = TodaySyncStatus.Live),
            "2026-11-28" to page("2026-11-28", empty = false, sync = TodaySyncStatus.Live),
            "2026-11-27" to page("2026-11-27", empty = true, sync = TodaySyncStatus.Syncing),
        )
        val dates = TodayRichTextCodec.buildStreamDates(
            anchorDate = anchor,
            registeredDates = setOf("2026-11-29", "2026-11-28", "2026-11-27", "2026-11-26"),
            pages = pages,
        )
        assertEquals(listOf("2026-11-30", "2026-11-28", "2026-11-27", "2026-11-26"), dates)
    }

    // MARK: - Session Status Priority

    @Test
    fun sessionStatusResolverFollowsCanonicalPriorityOrder() {
        val base = CatalogSession(
            id = "s1",
            machineId = "m1",
            projectId = "p1",
            title = "Task",
            status = "idle",
            archived = false,
            pinned = false,
            createdAt = "2026-11-30T00:00:00Z",
        )
        fun snap(
            session: CatalogSession,
            tier: StatusTier? = null,
            snoozedUntil: Long? = null,
            unread: Boolean = false,
        ): CatalogSnapshot {
            val statusView = tier?.let {
                val row = StatusViewRow(
                    id = session.id,
                    tier = it,
                    unread = unread,
                    snoozedUntil = snoozedUntil,
                )
                val layout = StatusViewLayout(
                    focus = if (it == StatusTier.Focus) listOf(row) else emptyList(),
                    later = if (it == StatusTier.Later) listOf(row) else emptyList(),
                    settled = if (it == StatusTier.Settled) listOf(row) else emptyList(),
                )
                StatusView(mine = layout, team = layout)
            }
            return CatalogSnapshot(1L, emptyList(), listOf(session), listOf("m1"), statusView = statusView)
        }

        // Waiting takes priority over running/unread
        val waiting = TodaySessionStatusResolver.resolve(
            "s1",
            snap(base.copy(awaitingUserSince = 15_000L, status = "busy"), tier = StatusTier.Focus, unread = true),
            missingTitle = "Missing",
            nowMs = 20_000L,
        )
        assertEquals(TodaySessionStatus.Waiting, waiting.status)

        // Running
        val running = TodaySessionStatusResolver.resolve(
            "s1",
            snap(base.copy(status = "running")),
            missingTitle = "Missing",
            nowMs = 20_000L,
        )
        assertEquals(TodaySessionStatus.Running, running.status)

        // Later (future snooze)
        val later = TodaySessionStatusResolver.resolve(
            "s1",
            snap(base, tier = StatusTier.Later, snoozedUntil = 20_000L + 3_600_000L * 2),
            missingTitle = "Missing",
            nowMs = 20_000L,
        )
        assertEquals(TodaySessionStatus.Later("2h"), later.status)

        // Settled / Archived
        val settled = TodaySessionStatusResolver.resolve(
            "s1",
            snap(base, tier = StatusTier.Settled),
            missingTitle = "Missing",
            nowMs = 20_000L,
        )
        assertEquals(TodaySessionStatus.SettledOrArchived, settled.status)

        // Unread
        val unread = TodaySessionStatusResolver.resolve(
            "s1",
            snap(base, tier = StatusTier.Focus, unread = true),
            missingTitle = "Missing",
            nowMs = 20_000L,
        )
        assertEquals(TodaySessionStatus.Unread, unread.status)

        // Idle
        val idle = TodaySessionStatusResolver.resolve("s1", snap(base), missingTitle = "Missing", nowMs = 20_000L)
        assertEquals(TodaySessionStatus.Idle, idle.status)

        // Missing
        val missing = TodaySessionStatusResolver.resolve("gone", null, missingTitle = "Missing", nowMs = 20_000L)
        assertEquals(TodaySessionStatus.Missing, missing.status)
        assertFalse(missing.isAccessible)
    }

    // MARK: - JSON & RuntimeProtocol

    @Test
    fun todayJsonAndRuntimeProtocolParsePagesSubtreesAndEvents() {
        val rawPage = JSONObject()
            .put("workspaceId", "ws-1")
            .put("userId", "u-1")
            .put("date", "2026-11-30")
            .put("isEmpty", false)
            .put("canUndo", true)
            .put("canRedo", false)
            .put("syncState", "live")
            .put("revision", 4)
            .put("snapshotBase64", "AQID")
            .put(
                "visible",
                JSONArray().put(
                    JSONObject()
                        .put("id", "n1")
                        .put("parentId", JSONObject.NULL)
                        .put("depth", 0)
                        .put("text", "Hello ${TodayRichTextCodec.MENTION_CHAR}")
                        .put("todo", "todo")
                        .put("collapsed", false)
                        .put("hasChildren", true)
                        .put("descendantCount", 2)
                        .put(
                            "mentions",
                            JSONArray().put(
                                JSONObject().put("start", 6).put("kind", "session").put("id", "s1"),
                            ),
                        ),
                ),
            )
        val parsed = TodayJson.page(rawPage)
        assertEquals("2026-11-30", parsed.date)
        assertEquals(TodaySyncStatus.Live, parsed.syncState)
        assertTrue(parsed.canUndo)
        assertFalse(parsed.canRedo)
        assertEquals("AQID", parsed.snapshotBase64)
        assertEquals(1, parsed.visible.size)
        assertEquals(TodayTodo.Todo, parsed.visible.single().todo)
        assertEquals("s1", parsed.visible.single().mentions.single().id)

        val pageEvent = RuntimeProtocol.event(
            JSONObject(rawPage.toString()).put("type", "todayPageUpdated"),
        ) as RuntimeEvent.TodayPageUpdated
        assertEquals("2026-11-30", pageEvent.page.date)
        assertEquals("n1", pageEvent.page.visible.single().id)

        val datesEvent = RuntimeProtocol.event(
            JSONObject()
                .put("type", "todayDatesChanged")
                .put("workspaceId", "ws-1")
                .put("userId", "u-1")
                .put("dates", JSONArray().put("2026-11-30").put("2026-11-29")),
        ) as RuntimeEvent.TodayDatesChanged
        assertEquals(listOf("2026-11-30", "2026-11-29"), datesEvent.dates)

        val cmdJson = TodayJson.encodeCommand(
            TodayCommandInput.Split(nodeId = "n1", offset = 3, intoChildren = true),
        )
        assertEquals("split", cmdJson.getString("type"))
        assertEquals("n1", cmdJson.getString("nodeId"))
        assertEquals(3, cmdJson.getInt("offset"))
        assertTrue(cmdJson.getBoolean("intoChildren"))
    }

    @Test
    fun crossDayCommandAndResultPreserveTheDestinationPageSelection() {
        val command = TodayJson.encodeCommand(TodayCommandInput.MoveAcross(
            ids = listOf("source"),
            targetDate = "2026-11-30",
            parentId = "parent",
            index = 1,
        ))
        assertEquals("moveAcross", command.getString("type"))
        assertEquals("source", command.getJSONArray("ids").getString(0))
        assertEquals("2026-11-30", command.getString("targetDate"))
        assertEquals("parent", command.getString("parentId"))
        assertEquals(1, command.getInt("index"))

        val source = JSONObject().put("workspaceId", "workspace").put("userId", "member")
            .put("date", "2026-11-29")
        val target = JSONObject(source.toString()).put("date", "2026-11-30")
            .put("focusIntent", JSONObject().put("kind", "blockSelect")
                .put("nodeIds", JSONArray().put("destination")))
        val result = TodayJson.commandOutcome(JSONObject().put("changed", true)
            .put("page", source).put("otherPage", target))
        assertEquals("2026-11-29", result.page.date)
        assertEquals("2026-11-30", result.otherPage?.date)
        assertEquals(TodayFocusTarget.BlockSelect(listOf("destination")), result.otherPage?.focusIntent)
    }

    // MARK: - Snapshot Cache (Plaintext Gating & Generation Fencing)

    @Test
    fun atomicSnapshotStoreEnforcesPlaintextGatingAndGenerationFencing() = runTest {
        val dir = Files.createTempDirectory("today-snap-test").toFile()
        try {
            var plaintext = true
            val store = AtomicTodaySnapshotStore(dir, isPlaintext = { plaintext })
            val scope = RuntimeScope("u-1", "ws-1")

            val gen1 = store.generation
            store.write(scope, "u-1", "2026-11-29", "AQID", gen1)
            store.write(scope, "u-1", "2026-11-30", "BAUG", gen1)

            assertEquals("BAUG", store.read(scope, "u-1", "2026-11-30"))
            assertEquals(listOf("2026-11-30", "2026-11-29"), store.listDates(scope, "u-1"))

            // Clearing advances generation: stale writes with gen1 must be silently ignored.
            store.clear()
            assertNull(store.read(scope, "u-1", "2026-11-30"))
            store.write(scope, "u-1", "2026-11-30", "CQk=", gen1)
            assertNull(store.read(scope, "u-1", "2026-11-30"))

            // Fresh generation works again.
            val gen2 = store.generation
            store.write(scope, "u-1", "2026-11-30", "Bwg=", gen2)
            assertEquals("Bwg=", store.read(scope, "u-1", "2026-11-30"))

            // Non-plaintext workspace blocks both reads and writes.
            plaintext = false
            assertNull(store.read(scope, "u-1", "2026-11-30"))
            assertEquals(emptyList<String>(), store.listDates(scope, "u-1"))
            store.write(scope, "u-1", "2026-11-28", "AQ==", store.generation)
            plaintext = true
            assertNull(store.read(scope, "u-1", "2026-11-28"))
        } finally {
            dir.deleteRecursively()
        }
    }

    // MARK: - TodayStore Lifecycle, Eviction, Member Switching, Rollover

    private class FakeTodayService : TodayService {
        override val events = MutableSharedFlow<ScopedRuntimeEvent>(extraBufferCapacity = 32)
        override var snapshotGeneration: Long = 1L
        var plaintext = true
        val opened = mutableListOf<Pair<String, String>>()
        val closed = mutableListOf<Pair<String, String>>()
        var datesByUser: Map<String, List<String>> = emptyMap()

        override fun isPlaintextWorkspace(workspaceId: String): Boolean = plaintext

        override suspend fun listDates(scope: RuntimeScope, userId: String): List<String> =
            datesByUser[userId].orEmpty()

        override suspend fun openPage(
            scope: RuntimeScope,
            userId: String,
            date: String,
            cachedSnapshotBase64: String?,
        ): TodayPageModel {
            opened.add(userId to date)
            return TodayPageModel(
                workspaceId = scope.workspaceId,
                userId = userId,
                date = date,
                visible = listOf(TodayNodeRow("row-$date", null, 0, "Note for $date", emptyList(), false, false, 0)),
                isEmpty = false,
                canUndo = false,
                canRedo = false,
                syncState = TodaySyncStatus.Live,
                revision = 1,
            )
        }

        override suspend fun closePage(scope: RuntimeScope, userId: String, date: String) {
            closed.add(userId to date)
        }

        override suspend fun closeAll(scope: RuntimeScope) {}

        override suspend fun getSubtree(scope: RuntimeScope, userId: String, date: String, rootId: String): TodaySubtreeModel =
            TodaySubtreeModel(scope.workspaceId, userId, date, rootId, false, null, emptyList(), emptyList(), true, false, false, TodaySyncStatus.Live, 1)

        override suspend fun runCommand(scope: RuntimeScope, userId: String, date: String, command: TodayCommandInput): TodayCommandOutcome =
            TodayCommandOutcome(true, TodayPageModel(scope.workspaceId, userId, date, emptyList(), true, false, false, TodaySyncStatus.Live, 2))

        override suspend fun extract(scope: RuntimeScope, userId: String, date: String, ids: List<String>, includeAncestors: Boolean): TodayExtractOutput =
            TodayExtractOutput("[]", "", null)

        override suspend fun appendSession(scope: RuntimeScope, userId: String, date: String, sessionId: String, cachedSnapshotBase64: String?): TodayAppendResult =
            TodayAppendResult("n1", null)

        override suspend fun readLocalSnapshot(scope: RuntimeScope, ownerUserId: String, date: String): String? = null
        override suspend fun writeLocalSnapshot(scope: RuntimeScope, ownerUserId: String, date: String, snapshotBase64: String, generation: Long) {}
        override suspend fun listLocalDates(scope: RuntimeScope, ownerUserId: String): List<String> = emptyList()
    }

    @Test
    fun todayStoreLoadsWindowEvictsDistantPagesSwitchesOwnerAndRollsOverMidnight() = runTest {
        val fake = FakeTodayService()
        val dates = (1..20).map { day -> "2026-11-%02d".format(day) }.reversed()
        fake.datesByUser = mapOf(
            "u-1" to dates,
            "u-2" to listOf("2026-11-18"),
        )
        var todayNow = "2026-11-20"
        val scope = RuntimeScope("u-1", "ws-1")
        val store = TodayStore(
            scope = scope,
            initialOwnerUserId = "u-1",
            initialAnchorDate = "2026-11-20",
            service = fake,
            coroutineScope = this,
            todayClock = { todayNow },
        )

        store.start()
        testScheduler.advanceUntilIdle()
        assertEquals("2026-11-20", store.state.value.anchorDate)
        assertTrue(
            "pages=${store.state.value.pages.keys} opened=${fake.opened} stream=${store.state.value.streamDates} reg=${store.state.value.registeredDates} plain=${store.state.value.isPlaintext}",
            store.state.value.pages.containsKey("2026-11-20"),
        )

        // Pin 2026-11-05 and load >12 pages; eviction closes distant dates while preserving anchor & pinned.
        store.pinDate("2026-11-05", true)
        for (d in dates) {
            store.ensureDateLoaded(d)
        }
        advanceUntilIdle()
        store.updateVisibleWindow(setOf("2026-11-01", "2026-11-02"))
        advanceUntilIdle()
        assertTrue(fake.closed.isNotEmpty())
        assertFalse("Anchor must never be evicted", fake.closed.any { it.second == "2026-11-20" })
        assertFalse("Pinned date must never be evicted", fake.closed.any { it.second == "2026-11-05" })

        // Midnight rollover advances anchor when viewing previous localToday
        todayNow = "2026-11-21"
        store.checkDayRollover()
        advanceUntilIdle()
        assertEquals("2026-11-21", store.state.value.localToday)
        assertEquals("2026-11-21", store.state.value.anchorDate)

        // Member switching loads teammate's dates and resets previous open pages
        store.switchOwner("u-2", anchorDate = "2026-11-18")
        advanceUntilIdle()
        assertEquals("u-2", store.state.value.ownerUserId)
        assertEquals("2026-11-18", store.state.value.anchorDate)
        assertTrue(store.state.value.registeredDates.contains("2026-11-18"))

        // Switching workspace to E2EE flips isPlaintext off cleanly
        fake.plaintext = false
        store.refreshPlaintextMode()
        advanceUntilIdle()
        assertFalse(store.state.value.isPlaintext)

        store.dispose()
        advanceUntilIdle()
    }

    @Test
    fun todayEditorVisualTransformationEmitsUnifiedPillsWithoutExtraSpacesAndMapsOffsets() {
        val raw = "See ${TodayRichTextCodec.MENTION_CHAR} now"
        val mentions = listOf(TodayMentionRef(start = 4, kind = "session", id = "s1"))
        val vt = TodayEditorVisualTransformation(
            mentions = mentions,
            selectedMentionOffset = null,
            resolveLabel = { "Fix Bug" to false },
            colors = TodayColors(
                background = androidx.compose.ui.graphics.Color.White,
                elevatedSurface = androidx.compose.ui.graphics.Color.White,
                label = androidx.compose.ui.graphics.Color.Black,
                secondaryLabel = androidx.compose.ui.graphics.Color.Gray,
                tertiaryLabel = androidx.compose.ui.graphics.Color.LightGray,
                separator = androidx.compose.ui.graphics.Color.LightGray,
                accent = androidx.compose.ui.graphics.Color.Blue,
                onAccent = androidx.compose.ui.graphics.Color.White,
                mentionFill = androidx.compose.ui.graphics.Color.Cyan,
                mentionSelectedFill = androidx.compose.ui.graphics.Color.Magenta,
                mentionSelectedStroke = androidx.compose.ui.graphics.Color.Blue,
                mentionDoneFill = androidx.compose.ui.graphics.Color.LightGray,
                checkboxDoneFill = androidx.compose.ui.graphics.Color.LightGray,
                toolbarChipFill = androidx.compose.ui.graphics.Color.Cyan,
                cardFill = androidx.compose.ui.graphics.Color.White,
                memberBannerFill = androidx.compose.ui.graphics.Color.Cyan,
                blockSelectionFill = androidx.compose.ui.graphics.Color.Cyan,
                memberAvatarFill = androidx.compose.ui.graphics.Color.Cyan,
                danger = androidx.compose.ui.graphics.Color.Red,
                dangerFill = androidx.compose.ui.graphics.Color.Red,
            ),
            isDone = false,
        )
        val transformed = vt.filter(androidx.compose.ui.text.AnnotatedString(raw))

        // No hard-coded spaces around the mention label.
        assertEquals("See Fix Bug now", transformed.text.text)
        assertTrue(transformed.text.spanStyles.none { it.item.background != androidx.compose.ui.graphics.Color.Unspecified })
        val pills = app.lody.android.designsystem.extractInlinePillRanges(transformed.text)
        assertEquals(1, pills.size)
        assertEquals("Fix Bug", transformed.text.text.substring(pills[0].start, pills[0].end))

        // Bidirectional OffsetMapping remains monotonic and bounded.
        val forward = (0..raw.length).map(transformed.offsetMapping::originalToTransformed)
        val reverse = (0..transformed.text.length).map(transformed.offsetMapping::transformedToOriginal)
        assertEquals(forward.sorted(), forward)
        assertEquals(reverse.sorted(), reverse)
        assertEquals(transformed.text.length, forward.last())
        assertEquals(raw.length, reverse.last())
    }
}
