package app.lody.android.runtime

import android.content.Context
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Coroutine facade. All WebView access and cancellation cleanup uses the main executor. */
open class WebViewRuntime internal constructor(
    override val scope: RuntimeScope,
    internal val backend: WebViewCloudRuntime,
) : CloudRuntime {
    constructor(context: Context, scope: RuntimeScope) : this(scope, WebViewCloudRuntime(context, "DataRuntime.html"))
    private val mutableState = MutableStateFlow(backend.status)
    override val state: StateFlow<RuntimeStatus> = mutableState.asStateFlow()
    private val mutableEvents = MutableSharedFlow<RuntimeEmission>(extraBufferCapacity = 64)
    override val events: Flow<RuntimeEmission> = mutableEvents.asSharedFlow()
    private var stateSubscription: AutoCloseable? = null
    private var eventSubscription: AutoCloseable? = null
    override suspend fun start() = withContext(Dispatchers.Main.immediate) {
        if (stateSubscription == null) stateSubscription = backend.observe { mutableState.value = it }
        if (eventSubscription == null) eventSubscription = backend.observeEvents { check(mutableEvents.tryEmit(it)) { "event_buffer_full" } }
        backend.start()
    }
    override suspend fun setActive(active: Boolean) = withContext(Dispatchers.Main.immediate) { backend.setActive(active) }
    override suspend fun stop() = withContext(Dispatchers.Main.immediate) {
        backend.stop()
        stateSubscription?.close(); stateSubscription = null
        eventSubscription?.close(); eventSubscription = null
        mutableState.value = backend.status
    }
    override suspend fun execute(command: RuntimeCommand): RuntimeResult = when (command) {
        is RuntimeCommand.ProviderDetail -> RuntimeResult.ProviderDetail(ProviderDetailsJson.detail(call("agentProviderDetail", JSONArray().put(ProviderDetailsJson.target(command.machineId, command.id)), CommandDeadline.QUERY) as JSONObject))
        is RuntimeCommand.ProviderProbe -> RuntimeResult.ProviderProbe(ProviderDetailsJson.probe(call("agentProviderProbe",
            JSONArray().put(ProviderDetailsJson.target(command.machineId, command.id, command.readModelOptions)),
            if (command.readModelOptions) CommandDeadline.PROVIDER_REFRESH else CommandDeadline.PROVIDER_PROBE) as JSONObject))
        is RuntimeCommand.ProviderOperation -> RuntimeResult.ProviderOperation(ProviderDetailsJson.operation(call("agentProviderOperation", JSONArray().put(ProviderDetailsJson.operationParams(command)), CommandDeadline.PROVIDER_OPERATION) as JSONObject))
        is RuntimeCommand.ProviderAuth -> RuntimeResult.ProviderAuth(ProviderDetailsJson.auth(call("agentProviderAuth", JSONArray().put(ProviderDetailsJson.authRequest(command.request)), CommandDeadline.PROVIDER_AUTH) as JSONObject))
        is RuntimeCommand.AgentProviders -> RuntimeResult.AgentProviders(AgentProviderJson.result(call("agentProviders", JSONArray().put(AgentProviderJson.request(command.action)), CommandDeadline.PROVIDER_PROBE) as JSONObject))
        is RuntimeCommand.AgentRoleSettings -> RuntimeResult.RoleSettings(RoleSettingsJson.result(call("agentRoleSettings", JSONArray().put(RoleSettingsJson.request(command.action)),
            if (command.action == RoleSettingsAction.List) CommandDeadline.QUERY else CommandDeadline.WRITE) as JSONObject))
        is RuntimeCommand.ShortcutSettings -> RuntimeResult.ShortcutSettings(ShortcutSettingsJson.result(call("shortcutSettings", JSONArray().put(ShortcutSettingsJson.request(command.action)),
            if (command.action is ShortcutSettingsAction.Save) CommandDeadline.WRITE else CommandDeadline.QUERY) as JSONObject))
        is RuntimeCommand.MachineSettings -> RuntimeResult.MachineSettings(MachineSettingsJson.result(call("machineSettings", JSONArray().put(MachineSettingsJson.request(command.action)),
            if (command.action is MachineSettingsAction.Rename || command.action is MachineSettingsAction.Remove) CommandDeadline.WRITE else CommandDeadline.QUERY) as JSONObject))
        // Discovery probes and connection tests may each take the computer's full 35 s.
        is RuntimeCommand.GitHosts -> RuntimeResult.GitHosts(GitHostsJson.outcome(call("gitHosts", JSONArray().put(GitHostsJson.request(command.action)), CommandDeadline.WRITE) as JSONObject))
        is RuntimeCommand.ProjectSettings -> RuntimeResult.ProjectSettings(ProjectSettingsJson.result(call("projectSettings", JSONArray().put(ProjectSettingsJson.request(command.action)),
            when (command.action) {
                is ProjectSettingsAction.SyncHistory,
                is ProjectSettingsAction.ImportHistory,
                is ProjectSettingsAction.ResolveHistoryConflict -> CommandDeadline.PROVIDER_OPERATION
                is ProjectSettingsAction.SetWorktree,
                is ProjectSettingsAction.SetDefaultMcp,
                is ProjectSettingsAction.RenameLocalProject,
                is ProjectSettingsAction.DeleteLocalProject -> CommandDeadline.WRITE
                else -> CommandDeadline.QUERY
            }) as JSONObject))
        is RuntimeCommand.MessageAction -> {
            val payload = JSONObject(command.payload.toString()).apply { command.billing?.let { put("billingEntitlement", it) } }
            RuntimeResult.MessageAction(call("messageAction", JSONArray().put(command.kind).put(payload), CommandDeadline.WRITE) as JSONObject)
        }
        is RuntimeCommand.ForkSession -> {
            val payload = JSONObject()
                .put("action", if (command.targetSessionId == null) "read" else "send")
                .put("sourceSessionId", command.sourceSessionId)
                .put("sourceTurnId", command.sourceTurnId)
                .apply {
                    command.targetSessionId?.let {
                        put("targetSessionId", it)
                        put("destination", command.destination.wire)
                        if (command.acknowledgeDirtySource) put("acknowledgeDirtySource", true)
                        if (command.sideChat) put("targetPlacement", "side-panel")
                    }
                }
            val value = call("messageAction", JSONArray().put("fork").put(payload), CommandDeadline.WRITE) as? JSONObject
            RuntimeResult.ForkSession(RuntimeProtocol.forkSession(value))
        }
        // Only the cloud runtime reads the plan; without it the free-turn notice stays hidden.
        RuntimeCommand.WorkspacePlan -> RuntimeResult.Plan(null)
        is RuntimeCommand.TurnQuota -> {
            val value = call("turnQuota", JSONArray().put(command.sessionId).put(command.billing ?: JSONObject.NULL), CommandDeadline.QUERY) as JSONObject
            RuntimeResult.Sent(value.optString("state", "allowed"), value.optString("reason").ifBlank { null })
        }
        is RuntimeCommand.SetTabClosed -> {
            val value = call("setTabClosed", JSONArray().put(command.id).put(command.closed), CommandDeadline.WRITE) as? JSONObject
            RuntimeResult.TabClosed(agentStopped = value?.opt("agentStopped") != false)
        }
        is RuntimeCommand.SetCollaborationStopped -> {
            call("setCollaborationStopped", JSONArray().put(command.id).put(command.stopped), CommandDeadline.WRITE)
            RuntimeResult.Accepted
        }
        is RuntimeCommand.UnlinkPullRequest -> {
            call("unlinkPullRequest", JSONArray().put(command.id).put(command.url), CommandDeadline.WRITE)
            RuntimeResult.Accepted
        }
        is RuntimeCommand.ArchiveSession -> {
            call("archiveSession", JSONArray().put(command.id).put(command.archived), CommandDeadline.WRITE)
            RuntimeResult.Accepted
        }
        is RuntimeCommand.RenameSession -> {
            call("renameSession", JSONArray().put(command.id).put(command.title), CommandDeadline.WRITE)
            RuntimeResult.Accepted
        }
        is RuntimeCommand.SetSessionOwner -> {
            call("setSessionOwner", JSONArray().put(command.id).put(command.userId), CommandDeadline.WRITE)
            RuntimeResult.Accepted
        }
        is RuntimeCommand.DeleteSession -> {
            val value = call("deleteSession", JSONArray().put(command.id).put(JSONArray(command.ids)), CommandDeadline.WRITE) as? JSONObject
            val ids = value?.optJSONArray("sessionIds") ?: JSONArray()
            RuntimeResult.Deleted((0 until ids.length()).map { ids.optString(it) })
        }
        is RuntimeCommand.SessionWorkspacePath -> {
            val value = call("sessionWorkspacePath", JSONArray().put(command.id), CommandDeadline.QUERY) as? JSONObject
            RuntimeResult.WorkspacePath(value?.optString("path")?.takeIf { it.isNotBlank() && !value.isNull("path") })
        }
        is RuntimeCommand.ConversationMarkdown -> {
            val args = JSONArray().put(command.sessionId).put(JSONObject(command.participants)).put(command.incompleteNotice)
            if (!command.throughMessageId.isNullOrEmpty()) args.put(command.throughMessageId)
            val value = call(
                "conversationMarkdown",
                args,
                CommandDeadline.QUERY,
            ) as? JSONObject ?: JSONObject()
            val result = if (value.optString("state") == "ready") ConversationMarkdownResult.Ready(
                markdown = value.optString("markdown"),
                estimatedTokens = value.optLong("estimatedTokens"),
                overBudget = value.optBoolean("overBudget"),
                toolCallsCollapsed = value.optBoolean("toolCallsCollapsed"),
                thinkingTruncated = value.optBoolean("thinkingTruncated"),
                terminalTrimmed = value.optBoolean("terminalTrimmed"),
                toolResultsTruncated = value.optInt("toolResultsTruncated"),
            ) else ConversationMarkdownResult.Empty
            RuntimeResult.ConversationMarkdown(result)
        }
        is RuntimeCommand.GenerateSessionTitle -> {
            val value = call("generateSessionTitle", JSONArray().put(command.id), CommandDeadline.TITLE_REGENERATION) as JSONObject
            val outcome = if (value.optString("state") == "ready") {
                val title = value.optString("title").trim()
                if (title.isNotEmpty()) GeneratedSessionTitleResult.Ready(title)
                else GeneratedSessionTitleResult.Failed(GenerateSessionTitleErrorCode.GenerationFailed)
            } else {
                GeneratedSessionTitleResult.Failed(
                    code = GenerateSessionTitleErrorCode.fromWire(value.optString("code", "generation_failed")),
                    message = value.optString("message").ifBlank { null },
                )
            }
            RuntimeResult.GeneratedTitle(outcome)
        }
        is RuntimeCommand.StatusView -> {
            val value = when (val status = command.command) {
                // A parent write is its own runtime method, never planned against a list.
                is app.lody.android.runtime.StatusViewCommand.SetParent -> call("setParentConversation", StatusViewJson.parentArgs(status), CommandDeadline.WRITE)
                else -> call("statusViewCommand", JSONArray().put(StatusViewJson.command(status)).put(command.scope?.key ?: JSONObject.NULL), CommandDeadline.WRITE)
            } as JSONObject
            RuntimeResult.StatusViewWrites((value.opt("writes") as? Number)?.toInt()?.coerceAtLeast(0) ?: 0)
        }
        RuntimeCommand.SnoozePresets -> RuntimeResult.SnoozePresets(StatusViewJson.presets(call("snoozePresets", deadline = CommandDeadline.QUERY) as JSONObject))
        is RuntimeCommand.MarkRead -> {
            call(
                "markSessionRead",
                JSONArray()
                    .put(command.id)
                    .put(command.lastReadAt ?: JSONObject.NULL)
                    .put(command.seenFailedUserMsgId ?: JSONObject.NULL),
                CommandDeadline.WRITE,
            )
            RuntimeResult.Accepted
        }
        is RuntimeCommand.MarkUnread -> {
            call("markSessionUnread", JSONArray().put(command.id), CommandDeadline.WRITE)
            RuntimeResult.Accepted
        }
        is RuntimeCommand.TodayListDates -> {
            val value = call("todayListDates", JSONArray().put(command.userId), CommandDeadline.QUERY) as JSONObject
            RuntimeResult.TodayDates(TodayJson.listDates(value))
        }
        is RuntimeCommand.TodayOpenPage -> {
            val args = JSONArray().put(command.userId).put(command.date)
                .put(command.cachedSnapshotBase64 ?: JSONObject.NULL)
            val value = call("todayOpenPage", args, CommandDeadline.QUERY) as JSONObject
            RuntimeResult.TodayPage(TodayJson.page(value))
        }
        is RuntimeCommand.TodayClosePage -> {
            call("todayClosePage", JSONArray().put(command.userId).put(command.date))
            RuntimeResult.Accepted
        }
        RuntimeCommand.TodayCloseAll -> {
            call("todayCloseAll")
            RuntimeResult.Accepted
        }
        is RuntimeCommand.TodayGetSubtree -> {
            val args = JSONArray().put(command.userId).put(command.date).put(command.rootId)
            val value = call("todayGetSubtree", args, CommandDeadline.QUERY) as JSONObject
            RuntimeResult.TodaySubtree(TodayJson.subtree(value))
        }
        is RuntimeCommand.TodayCommandCall -> {
            val args = JSONArray().put(command.userId).put(command.date).put(TodayJson.encodeCommand(command.command))
            val value = call("todayCommand", args, CommandDeadline.WRITE) as JSONObject
            RuntimeResult.TodayCommandOutcome(TodayJson.commandOutcome(value))
        }
        is RuntimeCommand.TodayExtract -> {
            val args = JSONArray().put(command.userId).put(command.date).put(JSONArray(command.ids)).put(command.includeAncestors)
            val value = call("todayExtract", args, CommandDeadline.QUERY) as JSONObject
            RuntimeResult.TodayExtracted(TodayJson.extract(value))
        }
        // The WebView runtime's Today rows carry no images, so there is nothing to resolve.
        is RuntimeCommand.TodayResolveImage ->
            throw RuntimeException(RuntimeFault("today_images_unsupported", RuntimeErrorCategory.UNSUPPORTED))
        is RuntimeCommand.TodayAppendSession -> {
            val args = JSONArray().put(command.userId).put(command.date).put(command.sessionId)
                .put(command.cachedSnapshotBase64 ?: JSONObject.NULL)
            val value = call("todayAppendSession", args, CommandDeadline.WRITE) as JSONObject
            RuntimeResult.TodayAppended(TodayJson.appendResult(value))
        }
        is RuntimeCommand.CreateTab -> {
            val value = call("createTab", JSONArray().put(command.parentId).put(command.id).put(command.title).put(backend.preferRoost).put(command.billing ?: JSONObject.NULL), CommandDeadline.WRITE) as JSONObject
            RuntimeResult.Created(CreationReceipt(command.id, value.getString("state"), value.optString("reason").ifBlank { null }))
        }
        is RuntimeCommand.GetCreationOptions -> RuntimeResult.Options(CreationJson.options(call("creationOptions", JSONArray().put(command.projectId ?: JSONObject.NULL).put(command.agentConfigId ?: JSONObject.NULL).put(command.includeOffline), CommandDeadline.QUERY) as JSONObject))
        RuntimeCommand.ListAgentRoles -> RuntimeResult.Roles(CreationJson.roles(call("agentRoles", deadline = CommandDeadline.QUERY) as JSONObject))
        RuntimeCommand.ListMcpCatalog -> RuntimeResult.McpCatalog(CreationJson.mcpCatalog(call("mcpCatalog", deadline = CommandDeadline.QUERY) as JSONObject))
        RuntimeCommand.ListProjectGroups -> {
            val rows = (call("projectGroups", deadline = CommandDeadline.QUERY) as JSONObject).optJSONArray("groups") ?: JSONArray()
            RuntimeResult.ProjectGroups((0 until rows.length()).map { rows.getJSONObject(it) }.map { group ->
                val members = group.optJSONArray("members") ?: JSONArray()
                ProjectGroup(
                    group.getString("id"), group.optString("name"),
                    group.optString("machineId").takeIf { !group.isNull("machineId") && it.isNotEmpty() },
                    group.optBoolean("conflict"),
                    (0 until members.length()).map { members.getJSONObject(it) }.map { member ->
                        ProjectGroupMember(
                            member.optString("id"), member.optString("kind"), member.optString("label"), member.optString("path"),
                            member.optString("repoFullName").takeIf { it.isNotEmpty() },
                            member.optString("machineId").takeIf { it.isNotEmpty() },
                        )
                    },
                    group.optString("ownerUserId"),
                )
            })
        }
        // Schedule failures arrive in-band as `{error}` (business faults with the runtime's code).
        // Reads replay the whole registry stream under the runtime's own 40 s budget (45 s contract,
        // which iOS waits for); this deadline only fences a lost reply and must not end first.
        RuntimeCommand.ListSchedules -> RuntimeResult.Schedules(ScheduleJson.list(ScheduleJson.checked(call("schedules", deadline = CommandDeadline.SCHEDULE_READ))))
        is RuntimeCommand.ScheduleDetail -> RuntimeResult.Schedule(ScheduleJson.detail(ScheduleJson.checked(call("scheduleDetail", JSONArray().put(command.scheduleId), CommandDeadline.SCHEDULE_READ))))
        is RuntimeCommand.ScheduleCommand -> {
            val value = ScheduleJson.checked(call("scheduleCommand", JSONArray().put(ScheduleJson.command(command.request)), CommandDeadline.WRITE))
            RuntimeResult.ScheduleWritten(value.optString("scheduleId").ifEmpty { command.request.scheduleId })
        }
        is RuntimeCommand.SessionLiveStatus -> {
            val args = JSONArray().put(command.sessionId).apply { command.machineId?.let { put(it) } }
            try {
                val value = ScheduleJson.checked(call("sessionLiveStatus", args, CommandDeadline.QUERY))
                RuntimeResult.SessionLiveStatus(ScheduleJson.sessionLiveStatus(value, command.sessionId))
            } catch (error: RuntimeException) {
                if (error.fault.code == "unsupported_command") {
                    RuntimeResult.SessionLiveStatus(
                        SessionLiveStatus(command.sessionId, "unknown", source = "none", reason = "unsupported_command"),
                    )
                } else throw error
            }
        }
        is RuntimeCommand.DecideProposal -> {
            val request = JSONObject().put("sessionId", command.sessionId).put("entryId", command.entryId)
                .put("itemId", command.itemId).put("decision", if (command.accept) "accept" else "dismiss")
            // Failures arrive in-band as `{error}` with the runtime's code, like schedule writes.
            val value = ScheduleJson.checked(call("decideProposal", JSONArray().put(request), CommandDeadline.WRITE))
            RuntimeResult.ProposalDecided(value.optString("outcome"), value.optString("scheduleId").ifEmpty { null })
        }
        is RuntimeCommand.InspectProposal -> {
            val request = JSONObject().put("sessionId", command.sessionId).put("entryId", command.entryId).put("itemId", command.itemId)
            RuntimeResult.ProposalInspected(ProposalInspection.parse(ScheduleJson.checked(call("inspectProposal", JSONArray().put(request)))))
        }
        is RuntimeCommand.RespondPermission -> {
            val answers = command.answers?.let { values ->
                JSONObject().apply { values.forEach { (key, value) -> put(key, if (value is List<*>) JSONArray(value) else value) } }
            }
            val args = JSONArray().put(command.sessionId).put(command.entryId).put(command.itemId).put(command.requestId).put(command.optionId)
                .put(answers ?: JSONObject.NULL)
            // Failures arrive in-band as `{error}` with the runtime's code, like proposal decisions.
            val value = ScheduleJson.checked(call("respondPermission", args, CommandDeadline.WRITE))
            RuntimeResult.PermissionAnswered(value.optString("state").ifEmpty { throw RuntimeException(runtimeFault("invalid_permission_reply")) })
        }
        is RuntimeCommand.ShortcutBody -> RuntimeResult.Shortcut(call("shortcutBody", JSONArray().put(command.id), CommandDeadline.QUERY) as JSONObject)
        is RuntimeCommand.LocalProjects -> {
            val (actionName, machineId, path, cursor, name, deadline) = when (val action = command.action) {
                RuntimeCommand.LocalProjectsAction.Machines ->
                    LocalProjectsWire("machines", null, null, null, null, CommandDeadline.QUERY)
                is RuntimeCommand.LocalProjectsAction.Roots ->
                    LocalProjectsWire("roots", action.machineId, null, null, null, CommandDeadline.QUERY)
                is RuntimeCommand.LocalProjectsAction.Browse ->
                    LocalProjectsWire("browse", action.machineId, action.path, action.cursor, null, CommandDeadline.QUERY)
                is RuntimeCommand.LocalProjectsAction.CreateDirectory ->
                    LocalProjectsWire("createDirectory", action.machineId, action.parentPath, null, action.name, CommandDeadline.WRITE)
                is RuntimeCommand.LocalProjectsAction.Add ->
                    LocalProjectsWire("add", action.machineId, action.path, null, null, CommandDeadline.WRITE)
                RuntimeCommand.LocalProjectsAction.Cancel ->
                    LocalProjectsWire("cancel", null, null, null, null, CommandDeadline.QUERY)
            }
            val args = JSONArray().put(actionName).put(command.browserId)
                .put(machineId ?: JSONObject.NULL).put(path ?: JSONObject.NULL)
                .put(cursor ?: JSONObject.NULL).put(name ?: JSONObject.NULL)
            RuntimeResult.LocalProjects(call("localProjects", args, deadline) as JSONObject)
        }
        is RuntimeCommand.LocalProjectBranches -> {
            val args = JSONArray().put(command.machineId).put(command.localProjectId).put(command.cursor ?: JSONObject.NULL)
            RuntimeResult.LocalProjectBranches(call("localProjectBranches", args, CommandDeadline.FILE_READ) as JSONObject)
        }
        is RuntimeCommand.MentionCatalog -> {
            val source = command.source
            val args = JSONArray().put(command.category).put(JSONObject().apply {
                source.sessionId?.let { put("sessionId", it) }; source.projectId?.let { put("projectId", it) }
                source.machineId?.let { put("machineId", it) }; source.agentConfigId?.let { put("agentConfigId", it) }
                source.cliType?.let { put("cliType", it) }; source.agentType?.let { put("agentType", it) }
            })
            val value = call("mentionCatalog", args, CommandDeadline.QUERY) as JSONObject
            val items = value.optJSONArray("items") ?: JSONArray()
            RuntimeResult.Mentions(MentionCatalogPage(
                (0 until items.length()).map { items.getJSONObject(it) }.map {
                    MentionCandidate(
                        it.getString("path"), it.optString("name", it.getString("path")), it.optString("kind", "file"),
                        it.optString("subtitle"), it.optString("insertText").ifBlank { null },
                        it.optString("emoji").ifBlank { null },
                        it.optString("revision").ifBlank { null },
                    )
                },
                value.optBoolean("truncated"), value.optBoolean("incomplete"),
            ))
        }
        // The session only; its first turn goes through `sendText` as an ordinary outbox write.
        is RuntimeCommand.CreateSession -> {
            val request = CreationJson.request(command.request).put("preferRoost", backend.preferRoost)
            command.billing?.let { request.put("billingEntitlement", it) }
            val value = call("createSession", JSONArray().put(request), CommandDeadline.WRITE) as JSONObject
            RuntimeResult.Created(CreationReceipt(
                command.request.sessionId,
                value.getString("state"),
                value.optString("reason").ifBlank { null },
                session = value.optJSONObject("session")?.let(CatalogJson::createdSession),
            ))
        }
        is RuntimeCommand.SendText -> {
            val payload = encodeSendTextPayload(command.request, command.billing)
            val value = call("sendText", JSONArray().put(payload), CommandDeadline.WRITE) as JSONObject
            val needsId = value.optString("state") in setOf("prepared", "accepted", "queued", "uploaded")
            if ((needsId || value.has("id")) && value.opt("id") != command.request.turnId) {
                RuntimeResult.Sent("unknown")
            } else value.sendResult(value.optString("state", "unknown"), value.optString("reason").ifBlank { null })
        }
        is RuntimeCommand.WatchSession -> {
            val admitted = withContext(Dispatchers.Main.immediate) { backend.noteWatchSession(command.id) }
            if (!admitted) return RuntimeResult.Accepted
            val args = JSONArray().put(command.id)
            if (command.historyStart != null || command.historyAnchorId != null) {
                args.put(command.historyStart ?: JSONObject.NULL)
                command.historyAnchorId?.let { args.put(it) }
            }
            call("watchSession", args, CommandDeadline.QUERY)
            RuntimeResult.Accepted
        }
        is RuntimeCommand.RetryPendingInput -> {
            val value = call("retryPendingInput", JSONArray().put(command.sessionId).put(command.inputId).put(command.options()), CommandDeadline.WRITE) as? JSONObject
            RuntimeResult.PendingInputRetried(value?.optString("state")?.ifBlank { null } ?: "pending", value?.opt("revisionId") as? String)
        }
        is RuntimeCommand.ForgetPendingInput -> {
            call("forgetPendingInput", JSONArray().put(command.sessionId).put(command.inputId), CommandDeadline.WRITE)
            RuntimeResult.Accepted
        }
        is RuntimeCommand.LoadOlderSession -> {
            call("loadOlderSession", JSONArray().put(command.id), CommandDeadline.QUERY)
            RuntimeResult.Accepted
        }
        is RuntimeCommand.EnsureSession -> {
            val quarantined = withContext(Dispatchers.Main.immediate) { backend.isSessionQuarantined(command.id) }
            if (quarantined) throw RuntimeException(runtimeFault("session_limit"))
            call("ensureSession", JSONArray().put(command.id), CommandDeadline.QUERY)
            RuntimeResult.Accepted
        }
        is RuntimeCommand.ReleaseReserve -> {
            call("releaseReserve", JSONArray().put(command.id))
            RuntimeResult.Accepted
        }
        is RuntimeCommand.CloseSession -> {
            withContext(Dispatchers.Main.immediate) { backend.noteCloseSession(command.id) }
            call("closeSession", JSONArray().put(command.id))
            RuntimeResult.Accepted
        }
        is RuntimeCommand.ItemDetail -> {
            val value = call("itemDetail", JSONArray().put(command.sessionId).put(command.entryId).put(command.itemId), CommandDeadline.QUERY)
            RuntimeResult.Detail(RuntimeProtocol.detail(value as JSONObject))
        }
        is RuntimeCommand.TurnDiff -> {
            val value = call("turnDiff", turnDiffArgs(command.sessionId, command.entryId, command.path, command.cursor), CommandDeadline.FILE_READ)
            RuntimeResult.Diff(RuntimeProtocol.diff(value as JSONObject))
        }
        is RuntimeCommand.WorkspaceChanges -> {
            val value = call("workspaceChanges", workspaceChangesArgs(command.sessionId, command.scope, command.cursor, command.limit), CommandDeadline.FILE_READ)
            RuntimeResult.WorkspaceChanges(RuntimeProtocol.workspaceChanges(value as JSONObject))
        }
        is RuntimeCommand.FileDiff -> {
            val value = call("fileDiff", fileDiffArgs(command.sessionId, command.path, command.scope, command.cursor), CommandDeadline.FILE_READ)
            RuntimeResult.Diff(RuntimeProtocol.diff(value as JSONObject))
        }
        is RuntimeCommand.ListDir -> {
            val value = call("listDir", listDirArgs(command.sessionId, command.relativePath, command.cursor, command.limit), CommandDeadline.FILE_READ)
            try { RuntimeResult.Directory(RuntimeProtocol.directory(value as JSONObject)) }
            catch (_: Exception) { throw RuntimeException(runtimeFault("invalid_directory")) }
        }
        is RuntimeCommand.ReadFile -> {
            val value = call("readFile", JSONArray().put(command.sessionId).put(command.path), CommandDeadline.FILE_READ)
            RuntimeResult.File(RuntimeProtocol.file(value as? JSONObject ?: JSONObject(), command.path))
        }
        is RuntimeCommand.ReadFileChunk -> {
            val args = JSONArray().put(command.sessionId).put(command.path).put(command.offset)
            if (!command.revision.isNullOrEmpty()) args.put(command.revision)
            val value = call("readFileChunk", args, CommandDeadline.FILE_READ)
            RuntimeResult.FileChunkResult(RuntimeProtocol.fileChunk(value as? JSONObject ?: JSONObject(), command.path))
        }
        is RuntimeCommand.ConversationShareMessages -> {
            val value = call("conversationShareMessages", JSONArray().put(command.sessionId), CommandDeadline.QUERY)
            RuntimeResult.ConversationShare(RuntimeProtocol.conversationShare(value as? JSONObject ?: JSONObject()))
        }
        is RuntimeCommand.StopTurn -> {
            call("controlTurn", JSONArray().put(command.sessionId).put(command.machineId).put(command.turnId), CommandDeadline.WRITE)
            RuntimeResult.Accepted
        }
        is RuntimeCommand.SteerTurn -> {
            val args = JSONArray()
                .put(command.sessionId)
                .put(command.machineId)
                .put(command.turnId)
                .put("steer")
                .put(command.messageId)
                .put(command.interrupt)
                .put(JSONObject().withQueueSource(command.source))
            val value = call("controlTurn", args, CommandDeadline.WRITE) as? JSONObject ?: JSONObject()
            RuntimeResult.TurnControlled(value.optString("state", "unknown"), value.optString("reason").ifBlank { null })
        }
        is RuntimeCommand.ManageMessageQueue -> {
            val value = call("manageMessageQueue", JSONArray().put(command.payload), CommandDeadline.WRITE) as? JSONObject ?: JSONObject()
            RuntimeResult.QueueManaged(value.optString("state", "unknown"), value.optString("reason").ifBlank { null }, value.opt("revisionId") as? String)
        }
        // The runtime's own 330 s / 100 s budgets end first; these deadlines only fence a lost reply.
        is RuntimeCommand.SessionPreview -> {
            val args = JSONArray().put(command.sessionId).put(command.action.wire)
            if (command.restart || command.stopProcess) {
                args.put(command.restart)
                if (command.stopProcess) args.put(true)
            }
            val value = call("sessionPreview", args, CommandDeadline.PREVIEW)
            RuntimeResult.Preview(PreviewJson.browser(value as? JSONObject ?: JSONObject()))
        }
        is RuntimeCommand.DeviceControl -> {
            val args = JSONArray().put(command.sessionId).put(PreviewJson.command(command.platform, command.command))
            val value = call(command.platform.method, args, CommandDeadline.DEVICE_CONTROL)
            RuntimeResult.Device(PreviewJson.reply(command.platform, value as? JSONObject ?: JSONObject()))
        }
        is RuntimeCommand.SessionAutomation -> {
            val args = JSONArray().put(command.sessionId).put(AutomationJson.command(command.command))
            val value = call("sessionAutomation", args, CommandDeadline.QUERY)
            RuntimeResult.Automation(AutomationJson.reply(value as? JSONObject ?: JSONObject()))
        }
        RuntimeCommand.Ping -> RuntimeResult.Pong(call("ping") as? Boolean ?: throw RuntimeException(runtimeFault("invalid_ping_reply")))
        RuntimeCommand.InspectSchema -> {
            val value = call("probeSchema", deadline = CommandDeadline.QUERY)
            try { RuntimeProtocol.schema(value as JSONObject) }
            catch (_: Exception) { throw RuntimeException(runtimeFault("invalid_schema_reply")) }
        }
    }
    internal suspend fun call(method: String, args: JSONArray = JSONArray(), deadline: CommandDeadline = CommandDeadline.CONTROL): Any? = withContext(Dispatchers.Main.immediate) {
        suspendCancellableCoroutine { continuation ->
            val handle = backend.request(method, args, deadline) { result ->
                result.fold(
                    { continuation.resume(it) },
                    { continuation.resumeWithException(RuntimeException(runtimeFault((it as? RuntimeFailure)?.code ?: "runtime_failed"))) },
                )
            }
            continuation.invokeOnCancellation {
                // Cleanup must outlive the cancelled caller, but never own application state.
                android.os.Handler(android.os.Looper.getMainLooper()).post { handle.close() }
            }
        }
    }
}

private fun pagingOptionsJson(cursor: String?, limit: Int?): JSONObject? {
    val trimmedCursor = cursor?.trim()?.takeIf { it.isNotEmpty() }
    val clampedLimit = CodeCollabPaging.clampLimit(limit)
    if (trimmedCursor == null && clampedLimit == null) return null
    return JSONObject().apply {
        trimmedCursor?.let { put("cursor", it) }
        clampedLimit?.let { put("limit", it) }
    }
}

/** `workspaceChanges` arguments; [DiffScope.Branch] sends no `scope` so older machines keep their default. */
internal fun workspaceChangesArgs(
    sessionId: String,
    scope: DiffScope?,
    cursor: String? = null,
    limit: Int? = null,
): JSONArray = JSONArray().put(sessionId).apply {
    scope?.wire?.let { put(it) }
    pagingOptionsJson(cursor, limit)?.let { put(it) }
}

/** `fileDiff` arguments; [DiffScope.Branch] sends no `scope` so older machines keep their default. */
internal fun fileDiffArgs(
    sessionId: String,
    path: String,
    scope: DiffScope?,
    cursor: String? = null,
): JSONArray = JSONArray().put(sessionId).put(path).apply {
    scope?.wire?.let { put(it) }
    pagingOptionsJson(cursor, null)?.let { put(it) }
}

/** `turnDiff` arguments with optional paging cursor. */
internal fun turnDiffArgs(
    sessionId: String,
    entryId: String,
    path: String,
    cursor: String? = null,
): JSONArray = JSONArray().put(sessionId).put(entryId).put(path).apply {
    pagingOptionsJson(cursor, null)?.let { put(it) }
}

/** `listDir` arguments with optional paging cursor and limit. */
internal fun listDirArgs(
    sessionId: String,
    relativePath: String,
    cursor: String? = null,
    limit: Int? = null,
): JSONArray = JSONArray().put(sessionId).put(relativePath).apply {
    pagingOptionsJson(cursor, limit)?.let { put(it) }
}

/** Wire JSON payload for `sendText`: omits [FieldUpdate.Inherit] fields so upstream keeps `composerBaseline`. */
internal fun encodeSendTextPayload(request: SendTextRequest, billing: JSONObject? = null): JSONObject =
    JSONObject()
        .put("sessionId", request.sessionId).put("turnId", request.turnId).put("text", request.text)
        .put("machineId", request.machineId).put("cliType", request.cliType).put("agentType", request.agentType)
        .put("steerTarget", request.steerTarget)
        .put("ownedRequest", request.ownedRequest)
        .put("ownedRevision", request.ownedRevision)
        .put("queue", request.queue)
        .put("guide", request.guide)
        .apply {
            if (request.switchAgent) put("switchAgentConfigId", requireNotNull(request.agentConfigId))
            else request.resume?.let { put("resume", it) }
            val runConfig = request.runConfig
            when (val model = runConfig.model) {
                FieldUpdate.Inherit -> Unit
                FieldUpdate.Clear -> put("modelId", JSONObject.NULL)
                is FieldUpdate.Set -> put("modelId", model.value)
            }
            when (val effort = runConfig.effort) {
                FieldUpdate.Inherit -> Unit
                FieldUpdate.Clear -> {
                    put("effort", JSONObject.NULL)
                    runConfig.reasoningEffortConfigId?.let { put("reasoningEffortConfigId", it) }
                }
                is FieldUpdate.Set -> {
                    put("effort", effort.value)
                    runConfig.reasoningEffortConfigId?.let { put("reasoningEffortConfigId", it) }
                }
            }
            runConfig.modeId?.let { put("modeId", it) }
            when (val role = request.role) {
                RoleSend.Inherit -> Unit
                RoleSend.None -> put("agentRoleId", JSONObject.NULL)
                is RoleSend.Role -> put("agentRoleId", role.id).put("agentConfigId", request.agentConfigId)
            }
            if (runConfig.configOptionValues.isNotEmpty()) put("configOptionValues", JSONObject(runConfig.configOptionValues))
            if (request.attachments.isNotEmpty()) put("attachments", JSONArray(request.attachments))
            if (request.quotes.isNotEmpty()) put("quotes", JSONArray(request.quotes.map { JSONObject().put("id", it.id).put("snapshot", it.snapshot).put("comment", it.comment) }))
            request.mcpServerIds?.let { put("mcpServerIds", JSONArray(it)) }
            request.projectMcpKey?.let { put("projectMcpKey", it) }
            billing?.let { put("billingEntitlement", it) }
        }

    private data class LocalProjectsWire(
        val action: String,
        val machineId: String?,
        val path: String?,
        val cursor: String?,
        val name: String?,
        val deadline: CommandDeadline,
    )
