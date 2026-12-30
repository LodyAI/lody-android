package app.lody.android.runtime
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
class RuntimeProtocolTest {
 @Test fun incrementalCatalogCommitsCompleteRevisionsAndRebasesAfterMissingParts() {
  val delta = CatalogDelta()
  fun frame(revision: Int, base: Int, index: Int, total: Int, table: String, runs: String, size: Int = 100) =
   delta.receive(JSONObject().put("type", "catalogDelta").put("revision", revision).put("baseRevision", base)
    .put("index", index).put("total", total).put("table", table).put("runs", org.json.JSONArray(runs)), size)
  fun sync(revision: Int) = delta.receive(JSONObject("""{"type":"synced","revision":$revision,"streams":2}"""), 0)
  fun committed(revision: Int) = (sync(revision) as CatalogDelta.Result.Committed).snapshot
  fun insert(value: String) = org.json.JSONArray().put(JSONObject().put("type","insert").put("rows", org.json.JSONArray().put(value))).toString()
  fun baseline(revision: Int, id: String) {
   frame(revision, 0, 0, 3, "projects", insert("""{"id":"$id","name":"P","machineId":"m","rootPath":""}"""))
   frame(revision, 0, 1, 3, "sessions", "[]")
   frame(revision, 0, 2, 3, "metadata", insert("""{"machineIds":["m"],"machineNames":{"m":"laptop"}}"""))
  }
  baseline(1, "p")
  val first = committed(1)!!
  assertEquals("p", first.projects.single().id)
  frame(2, 1, 0, 2, "projects", "[]")
  assertEquals(CatalogDelta.Result.Gap, sync(2))
  assertEquals(CatalogDelta.Result.Gap, frame(3, 2, 0, 1, "projects", "[]"))
  assertEquals(CatalogDelta.Result.Gap, frame(2, 1, 0, 1, "projects", """[{"type":"copy","source":0,"count":2}]"""))
  frame(2, 1, 0, 1, "projects", "[]")
  val removed = committed(2)!!
  assertTrue(removed.projects.isEmpty())
  assertEquals("laptop", removed.machineNames["m"])
  assertNull(committed(2))
  assertEquals(CatalogDelta.Result.Limit, frame(3, 2, 0, 1, "projects", "[]", 64 * 1024 * 1024 + 1))
  assertNull(sync(3))
  frame(4, 0, 0, 3, "projects", "[]")
  delta.expire(4)
  assertEquals(CatalogDelta.Result.Gap, sync(4))
  baseline(5, "replacement")
  assertEquals("replacement", committed(5)!!.projects.single().id)
  assertEquals("p", first.projects.single().id)
 }

 private val fixtures=JSONObject(File(System.getProperty("runtime.fixtures")).readText())
 private fun operationMessages(items: String): List<SessionMessage> = (RuntimeProtocol.event(JSONObject().put("type", "session").put("sessionId", "s")
  .put("session", """{"v":1,"status":"live","entries":[{"id":"event","role":"system","items":$items}]}""")) as RuntimeEvent.SessionUpdated).snapshot.messages
 @Test fun operationProgressAndRepliesSurviveTheNativeSessionBoundary() {
  val progress = operationMessages("""[{"itemId":"progress","rev":1,"type":"operation_progress","operation":{"cards":[{"id":"0","kind":"created","sessionId":"child","label":"Research","status":"running"}],"notices":[]}}]""").single()
  assertEquals("system", progress.role)
  assertEquals(OperationCard("child", "Research", "running", null), progress.operations.single().cards.single())
  val reply = operationMessages("""[{"itemId":"receipt","rev":1,"type":"operation_completion","operation":{"cards":[{"id":"0","kind":"reply","sessionId":"child","status":"succeeded","reply":"The answer"}],"notices":[]}}]""").single().operations.single()
  assertFalse(reply.creates)
  assertFalse(reply.sentMessages)
  assertEquals("The answer", reply.cards.single().reply)
  assertFalse(progress.operations.single().sentMessages)
 }
 @Test fun chatOperationProgressDecodesReplyKindAcrossAllStatusesWithoutReplyBody() {
  val single = operationMessages("""[{"itemId":"chat-progress","rev":1,"type":"operation_progress","operation":{"cards":[{"id":"0","kind":"reply","sessionId":"peer-1","label":"Reviewer","status":"running"}],"notices":[]}}]""").single()
  assertEquals("system", single.role)
  val singleEvent = single.operations.single()
  assertFalse(singleEvent.creates)
  // A chat progress row reads as sent messages, not as replies that have not arrived yet.
  assertTrue(singleEvent.sentMessages)
  assertEquals(OperationCard("peer-1", "Reviewer", "running", null, null, false), singleEvent.cards.single())
  val batch = operationMessages("""[{"itemId":"chat-many-progress","rev":2,"type":"operation_progress","operation":{"cards":[
   {"id":"0","kind":"reply","sessionId":"p1","label":"One","status":"created"},
   {"id":"1","kind":"reply","sessionId":"p2","label":"Two","status":"running"},
   {"id":"2","kind":"reply","sessionId":"p3","label":"Three","status":"succeeded"},
   {"id":"3","kind":"reply","sessionId":"p4","label":"Four","status":"failed"},
   {"id":"4","kind":"reply","sessionId":"p5","label":"Five","status":"cancelled"}
  ],"notices":[]}}]""").single().operations.single()
  assertFalse(batch.creates)
  assertEquals(
   listOf(
    OperationCard("p1", "One", "created", null, null, false),
    OperationCard("p2", "Two", "running", null, null, false),
    OperationCard("p3", "Three", "succeeded", null, null, false),
    OperationCard("p4", "Four", "failed", null, null, false),
    OperationCard("p5", "Five", "cancelled", null, null, false),
   ),
   batch.cards,
  )
 }
 @Test fun savedReplyRetainsFullMarkdownAndUpstreamTruncationIndependentlyOfDetail() {
  val full = "# Saved answer\n\n" + "Long reply with **formatting**.\n".repeat(40)
  val card = JSONObject().put("kind", "reply").put("sessionId", "deleted-target")
   .put("status", "succeeded").put("detail", "Separate detail").put("reply", full).put("replyTruncated", true)
  val item = JSONObject().put("type", "operation_completion").put("itemId", "saved")
   .put("operation", JSONObject().put("cards", org.json.JSONArray().put(card)))
  val decoded = operationMessages(org.json.JSONArray().put(item).toString()).single().operations.single().cards.single()
  assertEquals(full, decoded.reply)
  assertEquals("Separate detail", decoded.detail)
  assertTrue(decoded.replyTruncated)
  assertNull(app.lody.android.chat.SessionRelations.target(decoded.sessionId, emptyList()))
  card.remove("replyTruncated")
  assertFalse(operationMessages(org.json.JSONArray().put(item).toString()).single().operations.single().cards.single().replyTruncated)
 }
 @Test fun projectedSuppressionKeepsFailuresAndCancellationWithoutInventingTargets() {
  val events = operationMessages("""[{"itemId":"receipt","rev":1,"type":"operation_completion","operation":{"cards":[],"notices":[{"kind":"partial"},{"kind":"failed","detail":"Second: Machine offline"},{"kind":"cancelled","detail":"Third"}]}}]""").single().operations
  assertEquals(listOf("partial", "failed", "cancelled"), events.map { it.outcome })
  assertEquals("Second: Machine offline", events[1].error)
  assertTrue(events.all { it.cards.isEmpty() })
  assertTrue(operationMessages("""[{"itemId":"suppressed","rev":1,"type":"operation_completion","operation":{"cards":[],"notices":[]}}]""").isEmpty())
  val unknown = operationMessages("""[{"itemId":"batch","rev":1,"type":"operation_completion_batch","operation":{"cards":[],"notices":[{"kind":"batchUnknown","count":1}]}}]""").single().operations.single()
  assertTrue(unknown.deliveryUnknown)
  assertEquals(1, unknown.memberCount)
 }
 @Test fun batchProjectionPreservesMixedCreateReplyAndFailureDetails() {
  val events = operationMessages("""[{"itemId":"batch","rev":2,"type":"operation_completion_batch","operation":{"cards":[{"id":"a/0","kind":"created","sessionId":"first","status":"failed","detail":"Dispatch failed"},{"id":"b/0","kind":"reply","sessionId":"second","status":"succeeded","reply":"Finished"}],"notices":[{"kind":"batch","count":3},{"kind":"failed","detail":"Cannot dispatch"}]}}]""").single().operations
  assertEquals(3, events[0].memberCount)
  assertEquals("Cannot dispatch", events[1].error)
  assertTrue(events[2].creates)
  assertEquals("Dispatch failed", events[2].cards.single().detail)
  assertFalse(events[3].creates)
  assertEquals("Finished", events[3].cards.single().reply)
  assertTrue(operationMessages("""[{"type":"unknown"},{"type":"operation_completion"}]""").isEmpty())
 }
 @Test fun systemRowsCarryEditProposalsAndWebNoticesAndDropUnknownOnes() {
  val message = operationMessages("""[
   {"itemId":"edit","type":"system_notice","name":"schedule_edit_proposal","proposal":{"kind":"schedule_edit","proposalId":"p1","scheduleId":"sched","title":"Nightly","patch":{"title":"Morning","rule":{"kind":"weekdays","hour":8,"minute":0}},"baseActivityId":"a1","outcome":"applied"}},
   {"itemId":"fork","type":"system_notice","name":"session_fork_origin","meta":{"sourceSessionId":"source","sourceTitle":"Fix login"}},
   {"itemId":"resume","type":"system_notice","name":"resume_from_external_chat_history","meta":{"truncated":true}},
   {"itemId":"warn","type":"system_notice","name":"agent_warning","meta":{"source":"sessionStopTimedOut","message":"still running"}},
   {"itemId":"empty-warn","type":"system_notice","name":"agent_warning","meta":{}},
   {"itemId":"failed","type":"system_notice","name":"chat_failed","meta":{"reason":"agent_disconnected","message":"socket closed"}},
   {"itemId":"script","type":"worktree_script","phase":"setup","status":"failed","steps":[{"command":"pnpm build","status":"failed","output":"error"}]},
   {"itemId":"bad-script","type":"worktree_script","phase":"teardown","status":"failed","steps":[]},
   {"itemId":"broken","type":"system_notice","name":"schedule_edit_proposal","meta":{}},
   {"itemId":"future","type":"system_notice","name":"future_notice","meta":{"message":"hidden"}}
  ]""").single()
  val edit = message.proposals.single()
  assertTrue(edit.isEdit)
  assertEquals("applied", edit.outcome)
  assertEquals("sched", edit.scheduleId)
  assertEquals(ScheduleEditPatch("Morning", null, ScheduleRule("weekdays", hour = 8, minute = 0)), edit.patch)
  assertEquals(listOf(
   SystemNotice.ForkOrigin("fork", "source", "Fix login"),
   SystemNotice.ResumedHistory("resume", true),
   SystemNotice.Warning("warn", "sessionStopTimedOut", "still running"),
   SystemNotice.Failure("failed", "agent_disconnected", null, "socket closed"),
   SystemNotice.WorktreeScript("script", "setup", "failed", listOf(SystemNotice.ScriptStep("pnpm build", "failed", "error"))),
  ), message.notices)
  assertTrue(operationMessages("""[{"itemId":"future","type":"system_notice","name":"future_notice"}]""").isEmpty())
 }
 @Test fun anEditInspectionKeepsItsReasonAndDiff() {
  val live = ProposalInspection.parse(JSONObject("""{"state":"stale","isOwner":true,"currentTitle":"Nightly","currentRule":{"kind":"daily","hour":9,"minute":30,"timeZone":"UTC"},"timeZone":"UTC","promptDiff":[{"kind":"del","text":"a"},{"kind":"add","text":"b"},{"kind":"future","text":"c"}]}"""))
  assertEquals("stale", live.state)
  assertEquals(ScheduleRule("daily", hour = 9, minute = 30, timeZone = "UTC"), live.currentRule)
  assertEquals(listOf(PromptDiffLine("del", "a"), PromptDiffLine("add", "b")), live.promptDiff)
  assertNull(ProposalInspection.parse(JSONObject("""{"state":"unavailable","isOwner":false,"timeZone":"UTC"}""")).promptDiff)
 }
 @Test fun roostHistorySyncAndAnchorIdReachTheConversation() {
  val event = RuntimeProtocol.event(JSONObject().put("type", "session").put("sessionId", "s").put("historyAnchorId", "turn-42")
   .put("session", """{"v":1,"status":"live","entries":[],"historySync":{
    "source":"streams","phase":"retrying","httpStatus":503,"writeBlocked":true
   }}""")) as RuntimeEvent.SessionUpdated
  assertEquals(RoostHistorySync(RoostHistorySync.Source.Streams, RoostHistorySync.Phase.Retrying, 503, true), event.snapshot.historySync)
  assertEquals("turn-42", event.snapshot.historyAnchorId)
 }
 @Test fun conversationOverlayMatchesIosConnectingAndAutoReconnectSemantics() {
  assertNull(app.lody.android.chat.chatConnectionOverlaySlot(closedOrDraft = false, status = "live", connectingShown = false))
  assertNull(app.lody.android.chat.chatConnectionOverlaySlot(closedOrDraft = false, status = "live", connectingShown = true))
  assertNull(app.lody.android.chat.chatConnectionOverlaySlot(closedOrDraft = false, status = "syncing", connectingShown = false))
  assertEquals("connecting", app.lody.android.chat.chatConnectionOverlaySlot(closedOrDraft = false, status = "syncing", connectingShown = true))
  assertEquals("connecting", app.lody.android.chat.chatConnectionOverlaySlot(closedOrDraft = false, status = "offline", connectingShown = false))
  assertEquals("connecting", app.lody.android.chat.chatConnectionOverlaySlot(closedOrDraft = false, status = "failed", connectingShown = true))
  assertEquals("connecting", app.lody.android.chat.chatConnectionOverlaySlot(closedOrDraft = false, status = "stopped", connectingShown = false))
  assertNull(app.lody.android.chat.chatConnectionOverlaySlot(closedOrDraft = true, status = "offline", connectingShown = true))
  assertNull(app.lody.android.chat.chatConnectionOverlaySlot(closedOrDraft = false, status = "offline", connectingShown = true, overflow = true))
  assertNull(app.lody.android.chat.chatConnectionOverlaySlot(closedOrDraft = false, status = "syncing", connectingShown = true, overflow = true))
 }
 @Test fun overflowSessionEnvelopeDecodesWithoutEntriesAndMarksSnapshotTerminal() {
  val frame = JSONObject().put("type", "session").put("sessionId", "s-huge").put("session", """{"v":1,"overflow":true}""")
  val event = RuntimeProtocol.event(frame) as RuntimeEvent.SessionUpdated
  assertEquals("s-huge", event.snapshot.id)
  assertEquals("offline", event.snapshot.status)
  assertTrue(event.snapshot.overflow)
  assertTrue(event.snapshot.messages.isEmpty())
  assertFalse(event.snapshot.sendReady)
  assertFalse(event.snapshot.controlReady)
  val cachedFrame = JSONObject().put("type", "sessionCache").put("sessionId", "s-huge").put("session", """{"v":1,"overflow":true}""")
  val cached = RuntimeProtocol.event(cachedFrame) as RuntimeEvent.SessionCached
  assertTrue(cached.snapshot.overflow)
 }
 @Test fun usageProjectionPrefersContextThenFiveHours() {
  fun usage(json: String): SessionUsage? = (RuntimeProtocol.event(JSONObject().put("type", "session").put("sessionId", "s")
   .put("session", """{"v":1,"status":"live","entries":[],"usage":$json}""")) as RuntimeEvent.SessionUpdated).snapshot.usage
  val quota = """"quota":{"name":"Codex","windows":[{"duration":604800,"usedPercent":29},{"duration":18000,"usedPercent":0,"resetsAt":1900000000}]}"""
  assertFalse(usage("{}")!!.visible)
  assertFalse(usage("{$quota}")!!.visible)
  val eligible = usage("{\"quotaEligible\":true,\"modelId\":\"codex-model\",\"modelLabel\":\"Selected model\",$quota}")!!
  assertEquals("codex-model", eligible.modelId)
  assertEquals("Selected model", eligible.quota!!.name)
  assertEquals(0.0, eligible.triggerPercent!!, 0.0)
  assertEquals(listOf(604800.0, 18000.0), eligible.windows.map { it.duration })
  assertEquals(1900000000.0, eligible.windows.last().resetsAt!!, 0.0)
  val context = usage("{\"context\":{\"used\":250,\"size\":200},$quota}")!!
  assertEquals(100.0, context.triggerPercent!!, 0.0)
  assertEquals(250.0, context.context!!.used, 0.0)
  assertFalse(usage("{\"context\":{\"used\":20,\"size\":0}}")!!.visible)
  assertTrue(usage("{\"isContextCompacting\":true}")!!.visible)
  assertNull(usage("null"))
 }
 @Test fun malformedUsageDoesNotInventQuotaAndEmptyReportedPlanSurvives() {
  val parsed = SessionUsageJson.parse(JSONObject("""{"quotaEligible":true,"context":{"size":100,"used":-1},"quota":{"windows":[{"usedPercent":"20"},{"usedPercent":120,"duration":-3,"resetsAt":0}]}}"""))!!
  assertEquals(0.0, parsed.context!!.percent, 0.0)
  assertEquals(100.0, parsed.windows.single().usedPercent, 0.0)
  assertNull(parsed.windows.single().duration)
  assertNull(parsed.windows.single().resetsAt)
  val empty = SessionUsageJson.parse(JSONObject("""{"quotaEligible":true,"quota":{"windows":[]}}"""))!!
  assertNotNull(empty.quota)
  assertFalse(empty.visible)
 }
 @Test fun sessionTextKeepsOrderAndStreamingButOmitsToolPayloads() {
  val body="""{"v":1,"status":"live","entries":[{"id":"u","role":"user","finished":true,"items":[{"type":"text","text":"hello"}]},{"id":"a","role":"assistant","finished":false,"items":[{"type":"text","text":"First"},{"type":"tool_call","title":"private payload"},{"type":"text","text":"Second"},{"type":"proposed_plan","status":"cleared","markdown":"old plan"}]}]}"""
  val frame=JSONObject().put("type","session").put("sessionId","s").put("session",body)
  val snapshot=(RuntimeProtocol.event(frame) as RuntimeEvent.SessionUpdated).snapshot
  assertEquals("live",snapshot.status)
  assertEquals(listOf(SessionMessage("u","user","hello",false),SessionMessage("a","assistant","First\n\nSecond",true)),snapshot.messages.map { it.copy(items = emptyList()) })
 }
 @Test fun sessionKeepsEmptyUnfinishedAssistantAndTreatsEndedAtAsFinished() {
  val body="""{"v":1,"status":"live","entries":[{"id":"a-open","role":"assistant","userTurnId":"u-1","finished":false,"startedAt":1000,"timestamp":"2026-12-06T12:00:00Z","items":[]},{"id":"a-done","role":"assistant","finished":true,"items":[]},{"id":"a-ended","role":"assistant","finished":false,"endedAt":2000,"items":[]},{"id":"a-ended-text","role":"assistant","finished":false,"startedAt":1000,"endedAt":2500,"items":[{"type":"text","text":"Done"}]}]}"""
  val frame=JSONObject().put("type","session").put("sessionId","s").put("session",body)
  val snapshot=(RuntimeProtocol.event(frame) as RuntimeEvent.SessionUpdated).snapshot
  assertEquals(
   listOf(
    SessionMessage("a-open","assistant","",true,timestamp="2026-12-06T12:00:00Z",startedAt=1000L,userTurnId="u-1"),
    SessionMessage("a-ended-text","assistant","Done",false,startedAt=1000L,endedAt=2500L),
   ),
   snapshot.messages.map { it.copy(items = emptyList()) },
  )
 }
 @Test fun userEntryParsesGuideDeliveryWithoutTreatingAcceptedAsWarning() {
  val body="""{"v":1,"status":"live","entries":[{"id":"u1","role":"user","finished":true,"delivery":"confirming","items":[{"type":"text","text":"g1"}]},{"id":"u2","role":"user","finished":true,"delivery":"waiting","items":[{"type":"text","text":"g2"}]},{"id":"u3","role":"user","finished":true,"delivery":"rejected","items":[{"type":"text","text":"g3"}]},{"id":"u4","role":"user","finished":true,"delivery":"unknown","items":[{"type":"text","text":"g4"}]},{"id":"u5","role":"user","finished":true,"delivery":"accepted","items":[{"type":"text","text":"g5"}]},{"id":"a1","role":"assistant","finished":true,"delivery":"rejected","items":[{"type":"text","text":"ok"}]}]}"""
  val frame=JSONObject().put("type","session").put("sessionId","s").put("session",body)
  val messages=(RuntimeProtocol.event(frame) as RuntimeEvent.SessionUpdated).snapshot.messages
  assertEquals(listOf("confirming","waiting","rejected","unknown",null,null),messages.map { it.guideDelivery })
  assertTrue(messages[4].delivered)
 }
 @Test fun planApprovalCarriesItsPlanOptionsAndSettledOutcome() {
  val body="""{"v":1,"status":"live","entries":[{"id":"a","role":"assistant","finished":false,"items":[{"itemId":"p","type":"proposed_plan","status":"delta","markdown":"1. Draft"},{"itemId":"x","type":"tool_call","kind":"switch_mode","title":"Ready to code?","status":"pending","hasDetail":true,"plan":"1. Build","permission":{"requestId":"r","pending":true,"kind":"permission","options":[{"optionId":"yes","name":"Yes","kind":"allow_once"},{"optionId":"","name":"Broken"},{"optionId":"no","name":"No, keep planning","kind":"reject_once"}]}},{"itemId":"e","type":"tool_call","kind":"execute","title":"ls","status":"completed","plan":"ignored","hasDetail":false}]}]}"""
  val frame=JSONObject().put("type","session").put("sessionId","s").put("session",body)
  val items=(RuntimeProtocol.event(frame) as RuntimeEvent.SessionUpdated).snapshot.messages.single().items
  assertEquals(TurnItem.ProposedPlan("p","1. Draft",streaming=true),items[0])
  val approval=items[1] as TurnItem.Tool
  assertEquals("1. Build",approval.plan)
  assertTrue(approval.awaitingPermission)
  assertEquals(ToolPermission("r",true,listOf(PermissionOption("yes","Yes","allow_once"),PermissionOption("no","No, keep planning","reject_once"))),approval.permission)
  assertEquals("Only a plan approval carries a plan",null,(items[2] as TurnItem.Tool).plan)
  fun settled(fields: String) = (((RuntimeProtocol.event(JSONObject().put("type","session").put("sessionId","s").put("session",
   """{"v":1,"status":"live","entries":[{"id":"a","role":"assistant","finished":true,"items":[{"itemId":"x","type":"tool_call","kind":"switch_mode","title":"Ready to code?","status":"completed","permission":{"requestId":"r","pending":false,"kind":"permission","options":[{"optionId":"no","name":"No","kind":"reject_once"}]$fields}}]}]}"""))
   as RuntimeEvent.SessionUpdated).snapshot.messages.single().items.single() as TurnItem.Tool).permission!!)
  assertEquals("no",settled(",\"chosenOptionId\":\"no\"").chosenOptionId)
  assertFalse(settled(",\"chosenOptionId\":\"no\"").withdrawn)
  assertTrue(settled(",\"withdrawn\":true").withdrawn)
  assertNull(settled(",\"withdrawn\":true").chosenOptionId)
 }
 @Test fun askUserQuestionParsesItsQuestionsAndFailsClosedWhenMalformed() {
  fun permission(meta: String) = JSONObject().put("type","tool_call").put("itemId","q").put("kind","other").put("title","Ask").put("status","pending")
   .put("permission",JSONObject("{\"requestId\":\"r\",\"pending\":true,\"kind\":\"ask_user_question\",\"options\":[{\"optionId\":\"ok\",\"name\":\"Submit\",\"kind\":\"allow_once\"}]$meta}"))
  fun parse(meta: String): ToolPermission {
   val entry=JSONObject().put("id","a").put("role","assistant").put("finished",false).put("items",org.json.JSONArray().put(permission(meta)))
   val body=JSONObject().put("v",1).put("status","live").put("entries",org.json.JSONArray().put(entry))
   val event=JSONObject().put("type","session").put("sessionId","s").put("session",body.toString())
   return ((RuntimeProtocol.event(event) as RuntimeEvent.SessionUpdated).snapshot.messages.single().items.single() as TurnItem.Tool).permission!!
  }
  val good=parse(",\"questionMeta\":{\"source\":\"codex\",\"allowCustomAnswer\":false,\"questions\":[{\"id\":\"db\",\"header\":\"Database\",\"question\":\"Which one?\",\"options\":[{\"label\":\"Postgres\",\"description\":\"SQL\"}],\"multiSelect\":false,\"allowCustomAnswer\":true,\"isSecret\":true},{\"header\":\"Database\",\"question\":\"Extras?\",\"options\":[],\"multiSelect\":true}]}")
  assertTrue(good.question)
  val meta=good.questions!!
  assertEquals(QuestionMeta.Question("db","Database","Which one?",listOf(QuestionMeta.Option("Postgres","SQL")),false,true,true),meta.questions[0])
  assertEquals("Answers are keyed by id, else the unique question text",listOf("db","Extras?"),meta.questions.indices.map(meta::key))
  assertTrue("A question without options takes text",meta.allowsText(1))
  assertEquals("Missing metadata is not answerable",null,parse("").questions)
  assertEquals("An option without a label fails closed",null,parse(",\"questionMeta\":{\"questions\":[{\"header\":\"H\",\"question\":\"Q\",\"options\":[{\"description\":\"no label\"}],\"multiSelect\":false}]}").questions)
  assertEquals("No questions fails closed",null,parse(",\"questionMeta\":{\"questions\":[]}").questions)
  val answered=RuntimeProtocol.detail(JSONObject("{\"outcome\":{\"outcome\":\"selected\",\"optionId\":\"ok\",\"_meta\":{\"codex\":{\"requestUserInput\":{\"answers\":{\"db\":{\"answers\":[\"Postgres\"]}}}}}}}"))
  assertEquals(mapOf("db" to listOf("Postgres")),answered.answers)
  val suggested=ToolPermission("r",true,listOf(PermissionOption("always","Always","allow_always"),PermissionOption("once","Once","allow_once"),PermissionOption("no","No","reject_once")))
  assertEquals("Never suggests an always",  "once",suggested.suggested?.optionId)
  assertEquals("A refusal-first request suggests refusing","no",suggested.copy(options=suggested.options.reversed()).suggested?.optionId)
 }
 @Test fun legacyPendingRoostInputsAreIgnoredInSessionEnvelopes() {
  val body = """{"v":1,"status":"live","entries":[{"id":"owner","role":"user","finished":true,"items":[{"type":"text","text":"confirmed"}]}],"pendingRoostInputs":[{"id":"pending","timestamp":"2026-01-01","userId":"u","inputState":"unknown","items":[{"type":"text","text":"ignored"}]}]}"""
  val frame = JSONObject().put("type", "session").put("sessionId", "s").put("session", body)
  val messages = (RuntimeProtocol.event(frame) as RuntimeEvent.SessionUpdated).snapshot.messages
  assertEquals(listOf("owner"), messages.map { it.id })
 }
 @Test fun fileOnlyTurnsRetainAllFilesAndStats() {
  val files = org.json.JSONArray()
  repeat(9) { files.put(JSONObject().put("path", "src/file$it.kt").put("add", it).put("del", 2)) }
  files.put(JSONObject().put("path", ""))
  val entry = JSONObject().put("id", "a").put("role", "assistant").put("finished", true).put("items", org.json.JSONArray()).put("fileDiffs", files)
  val body = JSONObject().put("v", 1).put("status", "live").put("entries", org.json.JSONArray().put(entry))
  val event = JSONObject().put("type", "session").put("sessionId", "s").put("session", body.toString())
  val messages = (RuntimeProtocol.event(event) as RuntimeEvent.SessionUpdated).snapshot.messages
  assertEquals(9, messages.single().files.size)
  assertEquals(FileChange("src/file8.kt", 8, 2), messages.single().files.last())
 }
 @Test fun composerRoleIsKnownOnlyWhenTheLatestTurnSaysSo() {
  fun composer(json: String) = (RuntimeProtocol.event(JSONObject().put("type","session").put("sessionId","s")
   .put("session","""{"v":1,"status":"live","composer":$json,"entries":[]}""")) as RuntimeEvent.SessionUpdated).snapshot.composer!!
  assertEquals(RunChoice(agentRoleId = "r", roleKnown = true), composer("""{"agentRoleId":"r"}"""))
  assertEquals(RunChoice(roleKnown = true), composer("""{"agentRoleId":null}"""))
  assertEquals(RunChoice(), composer("""{}"""))
  assertEquals(RunChoice(mcpServerIds = listOf("s1", "s2")), composer("""{"mcpServerIds":["s1","s2"]}"""))
  assertEquals(RunChoice(mcpServerIds = emptyList()), composer("""{"mcpServerIds":[]}"""))
  assertEquals(RuntimeEvent.McpCatalogChanged, RuntimeProtocol.event(JSONObject().put("type", "mcpCatalogChanged")))
 }
 @Test fun composerChoiceAndUserAttachmentsAreParsed() {
  val body="""{"v":1,"status":"live","composerTurnKey":"turn:u","composer":{"modelId":"gpt","modeId":"plan","effort":"high","configOptionValues":{"fast":true}},"entries":[{"id":"u","role":"user","finished":true,"items":[{"type":"image_group","images":[{"id":"i1","fileName":"a.png"},{"id":"i2","fileName":"b.png"}]},{"type":"file","file":{"id":"f1","fileName":"notes.md","storageSessionId":"parent","transport":"r2","sizeBytes":12}}]}]}"""
  val snapshot=(RuntimeProtocol.event(JSONObject().put("type","session").put("sessionId","s").put("session",body)) as RuntimeEvent.SessionUpdated).snapshot
  // Agent switches (Fast) come back so the chip and sheet reopen on them; no Role was said.
  assertEquals(RunChoice("gpt","plan","high",mapOf("fast" to true)),snapshot.composer)
  assertEquals("turn:u",snapshot.composerTurnKey)
  // An attachment-only user turn stays in the transcript; pictures keep their image and
  // uploaded files what opening them needs: id, storing session, transport and size.
  val notes=app.lody.android.chat.SessionFileRef("f1","notes.md","parent","r2",12)
  assertEquals(listOf(
   MessageAttachment("a.png",true,TurnImage("i1","a.png",null,null,null)),
   MessageAttachment("b.png",true,TurnImage("i2","b.png",null,null,null)),
   MessageAttachment("notes.md",false,file=notes),
  ),snapshot.messages.single().attachments)
  assertTrue(notes.downloadable && notes.markdown)
  assertFalse(notes.copy(transport="local").downloadable)
 }
 @Test fun userImageAttachmentsKeepTheirSessionImage() {
  val body="""{"v":1,"status":"live","entries":[{"id":"u","role":"user","finished":true,"items":[{"type":"image","image":{"id":"i1","fileName":"a.png","storageSessionId":"shared","width":600,"height":400}},{"type":"image","image":{"fileName":"no-id.png"}},{"type":"file","file":{"id":"f1","fileName":"notes.md"}}]}]}"""
  val snapshot=(RuntimeProtocol.event(JSONObject().put("type","session").put("sessionId","s").put("session",body)) as RuntimeEvent.SessionUpdated).snapshot
  // An image the server can address renders as a picture; one without an id stays a chip.
  assertEquals(listOf(
   MessageAttachment("a.png",true,TurnImage("i1","a.png","shared",600,400)),
   MessageAttachment("no-id.png",true),
   MessageAttachment("notes.md",false,file=app.lody.android.chat.SessionFileRef("f1","notes.md")),
  ),snapshot.messages.single().attachments)
 }
 @Test fun unaddressableImagesStayChipsAndBadSizesAreDropped() {
  val body="""{"v":1,"status":"live","entries":[{"id":"u","role":"user","finished":true,"items":[{"type":"image","image":{"id":" ","fileName":"blank.png"}},{"type":"image","image":{"id":"i2","fileName":"odd.png","storageSessionId":" ","width":0,"height":-3}},{"type":"image_group","images":[{"fileName":"group-a.png"},{"id":"i3","fileName":"group-b.png","width":640,"height":0}]}]}]}"""
  val snapshot=(RuntimeProtocol.event(JSONObject().put("type","session").put("sessionId","s").put("session",body)) as RuntimeEvent.SessionUpdated).snapshot
  // A blank id is no address, so the picture stays a chip; a group mixes both by its own ids.
  // Zero or negative sizes and a blank storing session are dropped rather than carried.
  assertEquals(listOf(
   MessageAttachment("blank.png",true),
   MessageAttachment("odd.png",true,TurnImage("i2","odd.png",null,null,null)),
   MessageAttachment("group-a.png",true),
   MessageAttachment("group-b.png",true,TurnImage("i3","group-b.png",null,640,null)),
  ),snapshot.messages.single().attachments)
 }
 @Test fun sessionProjectionIsNotDropped() {
  val frame=JSONObject().put("type","session").put("sessionId","s").put("session", """{"v":1,"status":"live","entries":[]}""")
  assertNotNull(RuntimeProtocol.event(frame))
 }
 @Test fun sessionHistoryPageStateIsProjected() {
  val frame=JSONObject().put("type","session").put("sessionId","s").put("historyStart",24)
   .put("session", """{"v":1,"status":"live","entries":[],"historyHasMore":true,"historyLoading":true}""")
  val snapshot=(RuntimeProtocol.event(frame) as RuntimeEvent.SessionUpdated).snapshot
  assertTrue(snapshot.historyHasMore)
  assertTrue(snapshot.historyLoading)
  assertEquals(24,snapshot.historyStart)
 }
 @Test fun sessionCommandsCanBeReadyDuringHistorySync() {
  val frame=JSONObject().put("type","session").put("sessionId","s").put("session",
   """{"v":1,"status":"syncing","entries":[],"controlReady":true,"sendReady":false}""")
  val snapshot=(RuntimeProtocol.event(frame) as RuntimeEvent.SessionUpdated).snapshot
  assertEquals("syncing",snapshot.status)
  assertTrue(snapshot.controlReady)
  assertFalse(snapshot.sendReady)
 }
 @Test fun sharedFixturesDecodeToTypedResults() {
  assertEquals(setOf("ping","setActive","probeSchema"),RuntimeProtocol.capabilities(fixtures.getJSONObject("hostReady")))
  val event=RuntimeProtocol.event(fixtures.getJSONObject("catalog")) as RuntimeEvent.CatalogUpdated
  assertEquals("中文 😀",event.snapshot.sessions.single().title);assertEquals(7L,event.snapshot.revision)
  assertEquals(RuntimeEvent.Synced(7,2),RuntimeProtocol.event(fixtures.getJSONObject("synced")))
  assertEquals(RuntimeEvent.GrantRequested,RuntimeProtocol.event(fixtures.getJSONObject("grant")))
  assertEquals(setOf("m"),RuntimeProtocol.schema(fixtures.getJSONObject("schema")).machineIds)
 }
 @Test fun networkReadinessIsNotACatalogFailureAndDoesNotLeakRemoteText() {
  assertNull(RuntimeProtocol.event(JSONObject("""{"type":"networkStatus","status":"unavailable"}""")))
  assertNull(RuntimeProtocol.event(JSONObject("""{"type":"networkStatus","status":"authorization_required"}""")))
  assertEquals(RuntimeEvent.SyncFailed("network_or_auth"),RuntimeProtocol.event(JSONObject("""{"type":"syncError","reason":"network_or_auth"}""")))
  assertEquals(RuntimeEvent.SyncFailed("sync_failed"),RuntimeProtocol.event(JSONObject("""{"type":"syncError","reason":"private server contents"}""")))
 }
 @Test fun incompatibleOrIncompleteHandshakeFailsClosed() {
  assertThrows(Exception::class.java){RuntimeProtocol.capabilities(JSONObject("""{"protocol":1,"capabilities":["ping"]}"""))}
  assertThrows(Exception::class.java){RuntimeProtocol.capabilities(JSONObject("""{"protocol":2,"capabilities":["ping"]}"""))}
 }
 @Test fun malformedRequiredFieldsAreRejectedButFutureEventsIgnored() {
  assertThrows(Exception::class.java){RuntimeProtocol.event(JSONObject("""{"type":"synced","revision":"7","streams":2}"""))}
  assertThrows(Exception::class.java){RuntimeProtocol.event(JSONObject("""{"type":"catalog","revision":7,"catalog":{}}"""))}
  assertNull(RuntimeProtocol.event(JSONObject("""{"type":"futureEvent"}""")))
 }
 @Test fun browseFilesKeepsSafeEntriesFoldersFirstAndMapsFileOutcomes() {
  val listing = RuntimeProtocol.directory(JSONObject("""{"truncated":true,"entries":[{"name":"b.md","type":"file"},{"name":"src","type":"directory"},{"name":"A.md","type":"file"},{"name":"..","type":"directory"},{"name":"x/y","type":"file"},{"name":"link","type":"symlink"},{"type":"file"}]}"""))
  assertEquals(listOf(DirectoryEntry("src", true), DirectoryEntry("A.md", false), DirectoryEntry("b.md", false)), listing.entries)
  assertTrue(listing.truncated)
  assertThrows(IllegalArgumentException::class.java) { RuntimeProtocol.directory(JSONObject("{}")) }
  assertEquals(FileContent.Text("docs/a.md", "# A\n", 4), RuntimeProtocol.file(JSONObject("""{"status":"ok","path":"docs/a.md","kind":"text","text":"# A\n","bytes":4}"""), "docs/a.md"))
  assertEquals(FileContent.Binary("logo.png", 8, null, "iVBORw0KGgo="), RuntimeProtocol.file(JSONObject("""{"status":"ok","path":"logo.png","kind":"binary","base64":"iVBORw0KGgo=","bytes":8}"""), "logo.png"))
  assertEquals(FileContent.Failed("big.md", "too_large"), RuntimeProtocol.file(JSONObject("""{"status":"error","path":"big.md","code":"too_large"}"""), "big.md"))
  assertEquals(FileContent.Failed("odd.md", "read_failed"), RuntimeProtocol.file(JSONObject("""{"status":"ok","kind":"text"}"""), "odd.md"))
 }
 @Test fun catalogCarriesTheStatusViewLayoutAndPinSections() {
  val session = """{"id":"s","machineId":"m","projectId":"p","title":"t","status":"idle","archived":false,"pinned":true,"createdAt":"2026-01-01T00:00:00Z","orderKey":"a0","pinSectionId":"x","snoozedUntil":null}"""
  val layout = """{"pinned":[{"sectionId":"x","name":"Ops","rows":[{"id":"s","tier":"pinned","children":[],"activityAt":3,"unread":false,"snoozedUntil":null,"woken":false,"canManage":true,"canPrefer":true}],"hiddenCount":0}],"focus":[],"later":[],"settled":[],"nextChangeAt":null}"""
  fun catalog(view: String) = (RuntimeProtocol.event(JSONObject().put("type", "catalog").put("revision", 1).put("catalog",
   """{"projects":[],"sessions":[$session],"machineIds":["m"],"pinSections":[{"id":"x","name":"Ops","orderKey":"a0"},{"name":"no id"}],"statusView":$view}""")) as RuntimeEvent.CatalogUpdated).snapshot
  val snapshot = catalog("""{"mine":$layout,"team":$layout}""")
  assertEquals(listOf(PinSection("x", "Ops", "a0")), snapshot.pinSections)
  assertEquals("s", snapshot.statusView?.team?.pinned?.single()?.rows?.single()?.id)
  assertEquals("x", snapshot.sessions.single().pinSectionId)
  assertEquals("a0", snapshot.sessions.single().orderKey)
  // A layout this client cannot read leaves the catalog usable without one.
  val unreadable = catalog("""{"mine":$layout}""")
  assertEquals(null, unreadable.statusView)
  assertEquals(1, unreadable.sessions.size)
 }
 @Test fun previewsCrossTheNativeBoundary() {
  val token = RuntimeProtocol.event(JSONObject().put("type", "machineToken").put("operation", "previewToken").put("requestId", "r").put("intent", "{\"workspaceId\":\"w\"}"))
  assertEquals(RuntimeEvent.MachineTokenRequested("r", "previewToken", "{\"workspaceId\":\"w\"}"), token)
  val session = RuntimeProtocol.event(JSONObject().put("type", "session").put("sessionId", "s")
   .put("session", """{"v":1,"status":"live","entries":[],"preview":{"label":"localhost:5173","active":true}}""")) as RuntimeEvent.SessionUpdated
  assertEquals(BrowserPreview("localhost:5173", true), session.snapshot.preview)
  val catalog = RuntimeProtocol.event(JSONObject().put("type", "catalog").put("revision", 1).put("catalog",
   """{"projects":[],"sessions":[{"id":"s","machineId":"m","projectId":"p","title":"t","status":"idle","archived":false,"pinned":false,"createdAt":"2026-01-01T00:00:00Z","androidEmulatorPreviewRequestId":"req"}],"machineIds":["m","n"],"machineSimulators":{"m":"upgrade-required","n":"bogus"},"machineEmulators":{"n":"available"}}""")) as RuntimeEvent.CatalogUpdated
  assertEquals(mapOf("m" to "upgrade-required"), catalog.snapshot.machineSimulators)
  assertEquals(mapOf("n" to "available"), catalog.snapshot.machineEmulators)
  assertEquals("req", catalog.snapshot.sessions.single().androidEmulatorPreviewRequestId)
  val reply = PreviewJson.reply(DevicePlatform.ANDROID, JSONObject("""{"success":true,"devices":[{"id":"Pixel_8","name":"Pixel 8","runtime":"API 35","deviceType":"phone","state":"Shutdown","available":true,"occupancy":"other-session"},{"udid":"ios-only"}],
   "preview":{"operationId":"op","id":"Pixel_8","phase":"ready","transport":"remote","viewerUrl":"https://a-b.trycloudflare.com/v"}}"""))
  assertEquals(listOf("Pixel_8"), reply.devices?.map { it.id })
  assertEquals("other-session", reply.devices?.single()?.occupancy)
  assertEquals("ready", reply.preview?.phase)
  assertEquals(JSONObject().put("action", "start").put("udid", "U").toString(), PreviewJson.command(DevicePlatform.IOS, DeviceCommand.Start("U", "clear")).toString())
  assertEquals("saver", PreviewJson.command(DevicePlatform.ANDROID, DeviceCommand.Start("Pixel_8", "saver")).getString("quality"))
 }

 @Test fun turnDiffRetainsItsBaseAndCounts() {
  val diff = RuntimeProtocol.diff(JSONObject("""{"status":"ok","base":"turn","path":"a.kt","old":{"kind":"text","text":"a\n"},"new":{"kind":"text","text":"b\n"},"add":1,"del":1}"""))
  assertEquals("turn", diff.base)
  assertEquals("a\n", diff.oldText)
  assertEquals("b\n", diff.newText)
  assertEquals(1, diff.added)
  assertEquals(1, diff.removed)
  val current = RuntimeProtocol.diff(JSONObject("""{"status":"ok","base":"current","path":"a.kt","old":{"kind":"missing"},"new":{"kind":"text","text":"b\n"}}"""))
  assertEquals("current", current.base)
  assertEquals("", current.oldText)
 }

 @Test fun anOversizedDiffSideIsTooLargeRatherThanBinary() {
  val diff = RuntimeProtocol.diff(JSONObject("""{"status":"ok","base":"current","path":"big.kt","old":{"kind":"text","text":"a\n"},"new":{"kind":"too_large"}}"""))
  assertTrue(diff.tooLarge)
  assertNull(diff.newText)
  val binary = RuntimeProtocol.diff(JSONObject("""{"status":"ok","base":"current","path":"logo.png","old":{"kind":"missing"},"new":{"kind":"binary"}}"""))
  assertFalse(binary.tooLarge)
 }
 @Test fun diffKeepsAnOversizedSideDistinctFromBinary() {
  val oversized = RuntimeProtocol.diff(JSONObject("""{"status":"ok","path":"big.ts","old":{"kind":"text","text":"a"},"new":{"kind":"too_large"}}"""))
  assertTrue(oversized.tooLarge)
  assertNull(oversized.unavailable)
  val binary = RuntimeProtocol.diff(JSONObject("""{"status":"ok","path":"logo.png","old":{"kind":"binary"},"new":{"kind":"binary"}}"""))
  assertFalse(binary.tooLarge)
 }
 @Test fun workspaceChangesKeepOptionalCountsAndKinds() {
  val ready = RuntimeProtocol.workspaceChanges(JSONObject("""{"status":"ok","base":"abc","files":[
   {"path":"src/b.kt","add":4,"del":2,"kind":"modified"},{"path":"new.txt","kind":"added"},{"path":""}]}"""))
  assertEquals(
   WorkspaceChanges.Ready(listOf(
    WorkspaceChange("src/b.kt", 4, 2, "modified"),
    WorkspaceChange("new.txt", null, null, "added"),
   )),
   ready,
  )
  assertEquals(
   WorkspaceChanges.Unavailable("offline"),
   RuntimeProtocol.workspaceChanges(JSONObject("""{"status":"unavailable","reason":"offline"}""")),
  )
 }
 @Test fun queuedMessagesRetainIdentityAttachmentsQuotesAndRunConfig() {
  val body = """{"v":1,"status":"live","entries":[],"queuedMessages":[
   {"cid":"cid:1@peer:Map","id":"t1","task":"Fix tests","displayText":"Fix tests","editText":"Fix tests","paused":true,"isEditing":true,"editingStartedAt":1700000000000,"steering":false,"canSteer":true,"userId":"u1","userName":"Ada","timestamp":"2026-11-29T08:00:00Z",
    "quotes":[{"id":"q1","text":"Line 1","comment":"check"}],
    "attachments":[{"editId":"kept:0","type":"file","fileName":"report.md","fileId":"f1"}],
    "runConfig":{"modelId":"claude-sonnet","modeId":"plan","effort":"high","agentRoleId":"r1","agentRoleName":"Reviewer","configOptionValues":{"plan":true,"custom":"v"}}},
   {"cid":"","id":"dropped","task":"ignored"}
  ]}"""
  val snapshot = (RuntimeProtocol.event(JSONObject().put("type", "session").put("sessionId", "s").put("session", body)) as RuntimeEvent.SessionUpdated).snapshot
  val item = snapshot.queuedMessages.single()
  assertEquals("cid:1@peer:Map", item.cid)
  assertEquals("t1", item.id)
  assertTrue(item.paused)
  assertTrue(item.isEditing)
  assertEquals(1700000000000L, item.editingStartedAt)
  assertEquals(listOf(QueuedQuote("q1", "Line 1", "check")), item.quotes)
  assertEquals("report.md", item.attachments.single().displayName)
  assertEquals("kept:0", item.attachments.single().editId)
  val rc = item.runConfig!!
  assertEquals("claude-sonnet", rc.modelId)
  assertEquals("plan", rc.modeId)
  assertEquals("high", rc.effort)
  assertEquals("r1", rc.agentRoleId)
  assertEquals(true, rc.configOptionValues["plan"])
  val applied = app.lody.android.chat.applyQueuedRunConfig(rc, "fallback-m", "low", "auto", mapOf("fast" to false))
  assertEquals("claude-sonnet", applied.first)
  assertEquals("high", applied.second)
  assertEquals("plan", applied.third)
  assertEquals(mapOf<String, Any>("fast" to false, "plan" to true, "custom" to "v"), applied.fourth)
 }

 @Test fun sessionEnvelopeParsesLiveStatusAndMapsIntermediateStages() {
  val body = """{"v":1,"status":"syncing","liveStatus":{"type":"initializing","stage":"resuming","detail":"Resuming agent session"},"entries":[]}"""
  val snapshot = (RuntimeProtocol.event(JSONObject().put("type", "session").put("sessionId", "s").put("session", body)) as RuntimeEvent.SessionUpdated).snapshot
  assertEquals(
   LiveSessionStatus(type = "initializing", stage = "resuming", detail = "Resuming agent session"),
   snapshot.liveStatus,
  )
  assertEquals(
   app.lody.android.chat.LiveStatusCopy.Resource(app.lody.android.R.string.chat_live_status_resuming),
   app.lody.android.chat.resolveLiveStatusCopy(snapshot.liveStatus),
  )
  assertEquals(
   app.lody.android.chat.LiveStatusCopy.Resource(app.lody.android.R.string.chat_live_status_starting_agent),
   app.lody.android.chat.resolveLiveStatusCopy(LiveSessionStatus("initializing", "acp", "Starting agent process")),
  )
  assertEquals(
   app.lody.android.chat.LiveStatusCopy.Resource(app.lody.android.R.string.chat_live_status_cloning_repo),
   app.lody.android.chat.resolveLiveStatusCopy(LiveSessionStatus("initializing", "git-clone", "Cloning repository")),
  )
  assertEquals(
   app.lody.android.chat.LiveStatusCopy.Resource(app.lody.android.R.string.chat_live_status_preparing_worktree),
   app.lody.android.chat.resolveLiveStatusCopy(LiveSessionStatus("initializing", "git-clone", "Preparing worktree")),
  )
  assertEquals(
   app.lody.android.chat.LiveStatusCopy.Resource(app.lody.android.R.string.chat_live_status_project_prep_member, listOf(2, 4, "apps/api")),
   app.lody.android.chat.resolveLiveStatusCopy(LiveSessionStatus("initializing", "git-clone", """lody-project-prep:{"step":"member","done":2,"total":4,"path":"apps/api"}""")),
  )
  assertEquals(
   app.lody.android.chat.LiveStatusCopy.Literal("Downloading Codex runtime 65%"),
   app.lody.android.chat.resolveLiveStatusCopy(LiveSessionStatus("initializing", "managed-runtime", "Downloading Codex runtime 65%")),
  )
  assertEquals(
   app.lody.android.chat.LiveStatusCopy.Resource(app.lody.android.R.string.chat_live_status_finalizing),
   app.lody.android.chat.resolveLiveStatusCopy(LiveSessionStatus("running", phase = "finalizing")),
  )
  assertNull(app.lody.android.chat.resolveLiveStatusCopy(LiveSessionStatus("running")))
 }
 @Test fun versionedUserInputNeedsItsOwnProofEvenWithAnExplicitReply() {
  val events = org.json.JSONObject(File(System.getProperty("runtime.inputEvents")).readText()).getJSONArray("events")
  assertTrue(events.length() > 0)
  for (i in 0 until events.length()) {
   val row = events.getJSONObject(i)
   val name = row.getString("name")
   val want = row.getJSONObject("want")
   val snapshot = (RuntimeProtocol.event(row.getJSONObject("event")) as RuntimeEvent.SessionUpdated).snapshot
   val user = snapshot.messages.first { it.role == "user" }
   assertEquals(name, user.id, snapshot.messages.last().userTurnId)
   assertEquals(name, row.getString("inputRevision"), user.inputRevision)
   assertEquals(name, want.opt("inputResult") as? String, user.inputResult)
   assertEquals(name, want.getBoolean("delivered"), user.delivered)
   assertEquals(name, (want.opt("delivery") as? String)?.takeUnless { it == "accepted" }, user.guideDelivery)
   assertEquals(name, want.opt("status") as? String ?: "pending_apply", user.status)
   val queue = snapshot.queuedMessages.single()
   assertEquals(name, row.getString("queueRevision"), queue.cid)
   assertEquals(name, queue.cid.removePrefix("qr1:"), queue.revision)
  }
 }
 @Test fun sessionEntriesPropagateDeliveredOverlayAcceptedSteerAndReplyFallback() {
  val event = RuntimeProtocol.event(JSONObject().put("type", "session").put("sessionId", "s")
   .put("session", """{"v":1,"status":"live","entries":[
    {"id":"u-rpc","role":"user","status":"pending","delivered":true,"finished":true,"items":[{"itemId":"i1","type":"text","text":"RPC"}]},
    {"id":"u-replied","role":"user","status":"pending","finished":true,"items":[{"itemId":"i2","type":"text","text":"Replied"}]},
    {"id":"a-replied","role":"assistant","userTurnId":"u-replied","status":"streaming","finished":false,"items":[{"itemId":"i3","type":"text","text":"Working"}]},
    {"id":"u-steer","role":"user","status":"pending_apply","delivery":"accepted","finished":true,"items":[{"itemId":"i4","type":"text","text":"Steered"}]},
    {"id":"u-offline","role":"user","status":"pending","finished":true,"items":[{"itemId":"i5","type":"text","text":"Offline"}]}
   ]}""")) as RuntimeEvent.SessionUpdated
  val byId = event.snapshot.messages.associateBy { it.id }
  assertTrue(byId.getValue("u-rpc").delivered)
  assertEquals("pending", byId.getValue("u-rpc").status)
  assertTrue(byId.getValue("u-replied").delivered)
  assertTrue(byId.getValue("u-steer").delivered)
  assertFalse(byId.getValue("u-offline").delivered)
 }
 @Test fun sessionEntriesTolerateDuplicateIdsMissingItemsAndDuplicateFileDiffPaths() {
  val event = RuntimeProtocol.event(JSONObject().put("type", "session").put("sessionId", "s")
   .put("session", """{"v":1,"status":"live","entries":[
    {"id":"system-notice-1700000000000","role":"system","items":[{"itemId":"n1","type":"system_notice","name":"chat_failed","meta":{"reason":"agent_disconnected"}}]},
    {"id":"system-notice-1700000000000","role":"system","items":[{"itemId":"n2","type":"system_notice","name":"chat_failed","meta":{"reason":"acp_internal_error"}}]},
    {"id":"no-items","role":"assistant"},
    {"id":"a1","role":"assistant","finished":true,"items":[{"itemId":"t1","type":"text","text":"done"}],"fileDiffs":[{"path":"title","add":2,"del":1},{"path":"title","add":3,"del":0}]}
   ]}""")) as RuntimeEvent.SessionUpdated
  val ids = event.snapshot.messages.map { it.id }
  assertEquals(ids.size, ids.toSet().size)
  assertEquals(3, event.snapshot.messages.size)
  val assistant = event.snapshot.messages.first { it.id == "a1" }
  assertEquals(listOf("title"), assistant.files.map { it.path })
 }
 @Test fun forkSessionDecodesStateAndTypedRejectReason() {
  assertEquals(ForkSessionResult.Ready(worktreeAvailable = false), RuntimeProtocol.forkSession(JSONObject("""{"state":"ready"}""")))
  assertEquals(ForkSessionResult.Ready(worktreeAvailable = true), RuntimeProtocol.forkSession(JSONObject("""{"state":"ready","worktreeAvailable":true}""")))
  assertEquals(ForkSessionResult.Created, RuntimeProtocol.forkSession(JSONObject("""{"state":"created"}""")))
  assertEquals(
   ForkSessionResult.ConfirmationRequired(ForkConfirmationReason.SourceWorktreeDirty),
   RuntimeProtocol.forkSession(JSONObject("""{"state":"confirmation_required","reason":"source_worktree_dirty"}""")),
  )
  assertEquals(ForkSessionResult.Unknown, RuntimeProtocol.forkSession(JSONObject("""{"state":"confirmation_required","reason":"unknown_reason"}""")))
  assertEquals(ForkSessionResult.Rejected(ForkRejectReason.UnsupportedProvider), RuntimeProtocol.forkSession(JSONObject("""{"state":"rejected","reason":"unsupported_provider"}""")))
  assertEquals(ForkSessionResult.Rejected(ForkRejectReason.WorktreeUnavailable), RuntimeProtocol.forkSession(JSONObject("""{"state":"rejected","reason":"worktree_unavailable"}""")))
  assertEquals(ForkSessionResult.Rejected(ForkRejectReason.WorktreeFailed), RuntimeProtocol.forkSession(JSONObject("""{"state":"rejected","reason":"worktree_failed"}""")))
  assertEquals(ForkSessionResult.Rejected(ForkRejectReason.TurnUnavailable), RuntimeProtocol.forkSession(JSONObject("""{"state":"rejected"}""")))
  assertEquals(ForkSessionResult.Unknown, RuntimeProtocol.forkSession(JSONObject("""{"state":"unknown"}""")))
  assertEquals(ForkSessionResult.Unknown, RuntimeProtocol.forkSession(null))
 }
 @Test fun subagentTaskParsesObservedTimingModelEffortUsageAndNestedSteps() {
  val event = RuntimeProtocol.event(JSONObject().put("type", "session").put("sessionId", "s")
   .put("session", """{"v":1,"status":"live","entries":[
    {"id":"a1","role":"assistant","status":"in_progress","finished":false,"items":[
     {"itemId":"sub-1","type":"subagent_task","taskId":"run-1","status":"in_progress","actor":"Explore","description":"Inspect UI",
      "startedAtEpochSeconds":1700000100,"modelId":"claude-sonnet-4-6","reasoningEffort":"high","totalTokens":4200,"toolCallCount":3,
      "progressSummary":"Checking cards","group":"subagents",
      "run":{"sessionId":"root","state":"running","items":[
       {"itemId":"[\"sub-1\",\"call-1\"]","type":"tool_call","kind":"execute","title":"`git status`","status":"completed","hasDetail":true},
       {"itemId":"[\"sub-1\",\"run:1\"]","type":"tool_call","kind":"other","title":"codemode","status":"in_progress","hasDetail":true}
      ]}}
    ]}
   ]}""")) as RuntimeEvent.SessionUpdated
  val task = event.snapshot.messages.single().items.single() as TurnItem.Task
  assertEquals("Explore", task.actor)
  assertEquals("running", task.state)
  assertTrue(task.running)
  assertTrue(task.needsLiveTimer)
  assertEquals(1700000100.0, task.startedAtEpochSeconds!!, 0.001)
  assertNull(task.endedAtEpochSeconds)
  assertEquals("claude-sonnet-4-6", task.modelId)
  assertEquals("high", task.reasoningEffort)
  assertEquals(4200L, task.totalTokens)
  assertEquals(3, task.toolCallCount)
  assertEquals("codemode", task.latest)
  assertEquals(2, task.steps.size)
  assertTrue((task.steps[0] as TurnItem.Tool).hasDetail)
  assertTrue((task.steps[1] as TurnItem.Tool).hasDetail)
  assertEquals(75L, app.lody.android.chat.subagentElapsedSeconds(task, 1700000175.0))
  assertEquals("1m 15s", app.lody.android.chat.formatSubagentDuration(75L, "%1\$ds", "%1\$dm %2\$ds"))
  assertEquals("4.2K", app.lody.android.chat.formatCompactTaskCount(4200L))
 }
 @Test fun detailParsesCodemodeRawInputCodeAndRawOutputFallback() {
  val codemode = RuntimeProtocol.detail(JSONObject("""{
   "blocks":[],
   "rawInput":{"code":"return await tools.read('README.md');"},
   "rawOutput":{"ok":true}
  }"""))
  assertEquals(2, codemode.blocks.size)
  assertEquals(StepBlock.Code("return await tools.read('README.md');"), codemode.blocks[0])
  assertTrue((codemode.blocks[1] as StepBlock.Text).text.contains("\"ok\": true"))
  assertNotNull(codemode.rawInput)

  val rawOnly = RuntimeProtocol.detail(JSONObject("""{
   "blocks":[],
   "rawInput":{"query":"subagent"}
  }"""))
  assertTrue(rawOnly.blocks.isEmpty())
  assertTrue(rawOnly.rawInput!!.contains("\"query\": \"subagent\""))
 }
 @Test fun sessionParsesThoughtItemsForLiveHistoryAndThoughtOnlyTurns() {
  val event = RuntimeProtocol.event(JSONObject().put("type", "session").put("sessionId", "s-thought")
   .put("session", """{"v":1,"status":"live","revision":3,"entries":[
    {"id":"a-live","role":"assistant","finished":false,"items":[
     {"itemId":"th-1","type":"thought","text":"Inspecting Android TurnLayout."},
     {"itemId":"th-blank","type":"thought","text":"   "},
     {"itemId":"tc-1","type":"tool_call","kind":"read","title":"Read TurnLayout.kt","status":"completed","path":"TurnLayout.kt"},
     {"itemId":"txt-1","type":"text","text":"Ready to patch."}
    ]},
    {"id":"a-thought-only","role":"assistant","finished":true,"items":[
     {"itemId":"th-only","type":"thought","text":"Interrupted before answering."}
    ]}
   ]}""")) as RuntimeEvent.SessionUpdated
  assertEquals(2, event.snapshot.messages.size)
  val live = event.snapshot.messages[0]
  assertTrue(live.streaming)
  assertEquals("Ready to patch.", live.text)
  assertEquals(3, live.items.size)
  assertEquals(TurnItem.Thought("th-1", "Inspecting Android TurnLayout."), live.items[0])
  assertTrue(live.items[1] is TurnItem.Tool)
  assertEquals(TurnItem.Text("txt-1", "Ready to patch."), live.items[2])

  val thoughtOnly = event.snapshot.messages[1]
  assertFalse(thoughtOnly.streaming)
  assertEquals("", thoughtOnly.text)
  assertEquals(listOf(TurnItem.Thought("th-only", "Interrupted before answering.")), thoughtOnly.items)
 }

 @Test fun detailDecodesSafeRasterToolImagesAndDropsUnsafeOrMalformedOnes() {
  val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
  val pngBase64 = java.util.Base64.getEncoder().encodeToString(pngBytes)
  val jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
  val jpegBase64 = java.util.Base64.getEncoder().encodeToString(jpegBytes)
  val detail = RuntimeProtocol.detail(
   JSONObject(
    """{"blocks":[
      {"type":"content","content":{"type":"image","mimeType":"image/png","data":"${pngBase64.take(4)}\n${pngBase64.drop(4)}"}},
      {"type":"content","content":{"type":"image","uri":"data:image/jpg;base64,$jpegBase64"}},
      {"type":"content","content":{"type":"image","mimeType":"image/svg+xml","data":"PHN2Zy8+"}},
      {"type":"content","content":{"type":"image","mimeType":"image/png","uri":"https://evil.example/a.png"}},
      {"type":"content","content":{"type":"image","mimeType":"image/png","data":"not***base64"}},
      {"type":"content","content":{"type":"text","text":"Chart rendered"}}
    ]}"""
   )
  )
  assertEquals(
   listOf(
    StepBlock.Image(mimeType = "image/png", bytes = pngBytes, fileName = "image.png"),
    StepBlock.Image(mimeType = "image/jpeg", bytes = jpegBytes, fileName = "image.jpg"),
    StepBlock.Text("Chart rendered"),
   ),
   detail.blocks,
  )
 }

 @Test fun parsesThinkAskUserQuestionProposedPlanMetadataAndAssistantProposal() {
  val event = RuntimeProtocol.event(JSONObject("""{
   "type": "session",
   "sessionId": "s-1",
   "session": ${JSONObject.quote("""{
    "v": 1,
    "sessionId": "s-1",
    "status": "live",
    "entries": [
     {
      "id": "a-1",
      "role": "assistant",
      "finished": true,
      "items": [
       {
        "itemId": "q-1",
        "type": "tool_call",
        "kind": "think",
        "title": "Clarify target",
        "status": "pending",
        "permission": {
         "requestId": "req-q1",
         "pending": true,
         "kind": "ask_user_question",
         "options": [{"optionId": "allow", "name": "Submit", "kind": "allow_once"}],
         "questionMeta": {
          "allowCustomAnswer": true,
          "questions": [
           {"id": "scope", "header": "Scope", "question": "Which module?", "multiSelect": false, "options": [{"label": "Android"}]}
          ]
         }
        }
       },
       {
        "itemId": "plan-1",
        "type": "proposed_plan",
        "status": "completed",
        "isLatest": true,
        "turnId": "turn-42",
        "markdown": "## Plan\\n1. Fix it"
       },
       {
        "itemId": "notice-1",
        "type": "system_notice",
        "proposal": {
         "kind": "schedule",
         "title": "Nightly check",
         "prompt": "Run checks"
        }
       }
      ]
     }
    ]
   }""")}
  }""")) as RuntimeEvent.SessionUpdated

  val msg = event.snapshot.messages.single()
  assertEquals(3, msg.items.size)

  val questionTool = msg.items[0] as TurnItem.Tool
  assertEquals("think", questionTool.kind)
  assertTrue(questionTool.permission?.pending == true)
  assertTrue(questionTool.permission?.question == true)
  assertEquals("Scope", questionTool.permission?.questions?.questions?.single()?.header)

  val plan = msg.items[1] as TurnItem.ProposedPlan
  assertEquals("completed", plan.status)
  assertEquals(true, plan.isLatest)
  assertEquals("turn-42", plan.turnId)
  assertFalse(plan.streaming)

  val proposal = msg.items[2] as TurnItem.Proposal
  assertEquals("a-1", proposal.proposal.entryId)
  assertEquals("notice-1", proposal.proposal.itemId)
  assertEquals("schedule", proposal.proposal.kind)
  assertEquals("Nightly check", proposal.proposal.title)
 }
}
