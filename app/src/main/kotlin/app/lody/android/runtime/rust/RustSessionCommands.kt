package app.lody.android.runtime.rust

import app.lody.android.runtime.CatalogJson
import app.lody.android.runtime.CreationJson
import app.lody.android.runtime.CreationReceipt
import app.lody.android.runtime.ProposalInspection
import app.lody.android.runtime.RuntimeCommand
import app.lody.android.runtime.RuntimeErrorCategory
import app.lody.android.runtime.RuntimeException as LodyRuntimeException
import app.lody.android.runtime.RuntimeFault
import app.lody.android.runtime.RuntimeResult
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.ScheduleJson
import app.lody.android.runtime.encodeSendTextPayload
import app.lody.android.runtime.options
import app.lody.android.runtime.sendResult
import app.lody.android.runtime.withQueueSource
import org.json.JSONArray
import org.json.JSONObject

internal fun RuntimeCommand.needsInputProtocol(): Boolean = when (this) {
    is RuntimeCommand.SendText -> request.ownedRequest != null || request.ownedRevision != null || request.steerTarget != null
    is RuntimeCommand.RetryPendingInput -> pendingOffer || ownedRequest != null || ownedRevision != null || readOnly || steerTarget != null || source != null
    is RuntimeCommand.SteerTurn -> source != null
    is RuntimeCommand.ManageMessageQueue -> {
        val order = payload.optJSONArray("orderedIds")
        payload.optString("itemId").startsWith("qr1:") || payload.optString("queueSourceCid").startsWith("qr1:") ||
            payload.has("queueSourceRevision") || payload.has("queueOperationId") || payload.has("expectedIds") ||
            (order != null && (0 until order.length()).any { order.optString(it).startsWith("qr1:") })
    }
    else -> false
}

// The legacy session commands do not implement encrypted Roost. The "runtime"
// namespace invokes the same RPCs as the Swift client, including history selection.
internal fun sessionCall(
    scope: RuntimeScope,
    command: RuntimeCommand,
    preferRoost: Boolean,
): Pair<String, JSONObject>? {
    fun session(id: String) = JSONObject().put("sessionId", id)
    val call = when (command) {
        is RuntimeCommand.GetCreationOptions -> "creationOptions" to JSONObject()
            .put("projectId", command.projectId).put("agentConfigId", command.agentConfigId)
            .put("includeOffline", command.includeOffline)
        RuntimeCommand.ListAgentRoles -> "agentRoles" to JSONObject().put("action", "list").put("userId", scope.accountId)
        RuntimeCommand.ListMcpCatalog -> "mcpCatalog" to JSONObject().put("userId", scope.accountId)
        is RuntimeCommand.CreateSession -> {
            val r = command.request
            // Outbox sends the first turn separately. Never include a prompt here.
            val title = listOfNotNull(r.title, r.displayText, r.text).firstOrNull { it.isNotBlank() }
                ?.trim()?.take(80).orEmpty()
            "createSession" to session(r.sessionId)
                .put("machineId", r.machineId).put("agentConfigId", r.agentConfigId)
                .put("userId", scope.accountId).put("title", title).put("preferRoost", preferRoost)
                .put("billingEntitlement", command.billing ?: JSONObject.NULL)
                .put("agentRoleId", r.agentRoleId)
                .apply {
                    when {
                        r.parentSessionId != null -> put("parentSessionId", r.parentSessionId)
                        r.projectId?.startsWith("group:") == true -> put("projectGroupId", r.projectId.removePrefix("group:"))
                        else -> put("projectId", r.projectId).put("branch", r.branch).put("useWorktree", r.worktree)
                    }
                }
        }
        is RuntimeCommand.CreateTab -> "createTab" to session(command.id)
            .put("parentSessionId", command.parentId).put("title", command.title)
            .put("preferRoost", preferRoost).put("billingEntitlement", command.billing ?: JSONObject.NULL)
        is RuntimeCommand.TurnQuota -> "checkTurnQuota" to session(command.sessionId)
            .put("billingEntitlement", command.billing ?: JSONObject.NULL)
        is RuntimeCommand.SendText -> "sendTurn" to encodeSendTextPayload(command.request, command.billing).apply {
            put("id", remove("turnId"))
            put("userId", scope.accountId)
            put("reasoningEffort", remove("effort"))
            put("attachmentBlocks", remove("attachments"))
            if (command.request.guide) remove("queue")
            if (command.request.quotes.isNotEmpty()) {
                put("quotes", JSONArray(command.request.quotes.map {
                    JSONObject().put("id", it.id).put("text", it.snapshot).put("comment", it.comment)
                }))
            }
            wrapClearableFields()
        }
        is RuntimeCommand.WatchSession -> "openSession" to session(command.id)
            .put("historyStart", command.historyStart).put("historyAnchorId", command.historyAnchorId)
        is RuntimeCommand.LoadOlderSession -> "loadOlderSession" to session(command.id)
        is RuntimeCommand.CloseSession -> "closeSession" to session(command.id)
        is RuntimeCommand.EnsureSession -> "ensureSession" to session(command.id)
        is RuntimeCommand.ReleaseReserve -> "releaseReserve" to session(command.id)
        is RuntimeCommand.RetryPendingInput -> "retryPendingInput" to command.options().put("sessionId", command.sessionId).put("inputId", command.inputId)
        is RuntimeCommand.ForgetPendingInput -> "forgetPendingInput" to session(command.sessionId).put("inputId", command.inputId)
        is RuntimeCommand.SessionLiveStatus -> "sessionLiveStatus" to session(command.sessionId).put("machineId", command.machineId)
        is RuntimeCommand.StopTurn -> "controlTurn" to session(command.sessionId)
            .put("machineId", command.machineId).put("turnId", command.turnId).put("action", "stop")
        is RuntimeCommand.SteerTurn -> "controlTurn" to session(command.sessionId)
            .put("machineId", command.machineId).put("turnId", command.turnId).put("action", "steer")
            .put("messageId", command.messageId).put("interrupt", command.interrupt).withQueueSource(command.source)
        is RuntimeCommand.MessageAction -> {
            val action = when (command.kind) {
                "edit" -> "editSession"
                "fork" -> "forkSession"
                else -> return null
            }
            action to JSONObject(command.payload.toString()).put("userId", scope.accountId)
                .put("billingEntitlement", command.billing ?: JSONObject.NULL)
        }
        is RuntimeCommand.InspectProposal -> "inspectProposal" to session(command.sessionId)
            .put("entryId", command.entryId).put("itemId", command.itemId)
        is RuntimeCommand.ManageMessageQueue -> "manageMessageQueue" to JSONObject(command.payload.toString()).apply {
            put("userId", scope.accountId)
            if (optString("action") == "save") {
                if (isNull("modeId")) remove("modeId")
                wrapClearableFields()
            }
        }
        is RuntimeCommand.RespondPermission -> "respondPermission" to session(command.sessionId)
            .put("entryId", command.entryId).put("itemId", command.itemId).put("requestId", command.requestId)
            .put("optionId", command.optionId).put("answers", command.answers?.let { JSONObject(it) })
        is RuntimeCommand.DecideProposal -> "decideProposal" to session(command.sessionId)
            .put("entryId", command.entryId).put("itemId", command.itemId)
            .put("decision", if (command.accept) "accept" else "dismiss")
        is RuntimeCommand.DeleteSession -> "deleteSession" to session(command.id).put("sessionIds", JSONArray(command.ids))
        else -> return null
    }
    call.second.put("workspaceId", scope.workspaceId)
    return call
}

private fun JSONObject.wrapClearableFields() {
    for (field in listOf("modelId", "reasoningEffort", "agentRoleId")) {
        if (has(field) && optJSONObject(field) == null) put(field, JSONObject().put("value", get(field)))
    }
}

internal fun sessionResult(command: RuntimeCommand, data: JSONObject): RuntimeResult? {
    fun invalid(): Nothing = throw LodyRuntimeException(RuntimeFault("invalid_session_reply", RuntimeErrorCategory.RUNTIME))
    fun state() = (data.opt("state") as? String)?.takeIf { it.isNotBlank() } ?: invalid()
    fun reason() = (data.opt("reason") as? String)?.ifBlank { null }
    fun created(id: String): RuntimeResult.Created {
        val session = data.optJSONObject("session")?.let(CatalogJson::createdSession)
        val state = state()
        if (session != null && session.id != id) invalid()
        if (state == "created" && session == null) invalid()
        return RuntimeResult.Created(CreationReceipt(id, state, reason(), session = session))
    }
    return when (command) {
        is RuntimeCommand.GetCreationOptions -> RuntimeResult.Options(CreationJson.options(data))
        RuntimeCommand.ListAgentRoles -> RuntimeResult.Roles(CreationJson.roles(data))
        RuntimeCommand.ListMcpCatalog -> RuntimeResult.McpCatalog(CreationJson.mcpCatalog(data))
        is RuntimeCommand.CreateSession -> created(command.request.sessionId)
        is RuntimeCommand.CreateTab -> created(command.id)
        is RuntimeCommand.TurnQuota -> RuntimeResult.Sent(state(), reason())
        is RuntimeCommand.SendText -> {
            val state = state()
            val id = data.opt("id")
            if (id != null && id != command.request.turnId) invalid()
            if (state in setOf("prepared", "uploaded", "queued", "accepted") && id == null) invalid()
            data.sendResult(state, reason())
        }
        is RuntimeCommand.StopTurn, is RuntimeCommand.SteerTurn -> RuntimeResult.TurnControlled(state(), reason())
        is RuntimeCommand.ManageMessageQueue -> RuntimeResult.QueueManaged(state(), reason(), data.opt("revisionId") as? String)
        is RuntimeCommand.RespondPermission -> RuntimeResult.PermissionAnswered(state())
        is RuntimeCommand.MessageAction -> RuntimeResult.MessageAction(data)
        is RuntimeCommand.InspectProposal -> RuntimeResult.ProposalInspected(ProposalInspection.parse(data))
        is RuntimeCommand.DecideProposal -> RuntimeResult.ProposalDecided(data.getString("outcome"), data.opt("scheduleId") as? String)
        is RuntimeCommand.SessionLiveStatus -> RuntimeResult.SessionLiveStatus(ScheduleJson.sessionLiveStatus(data, command.sessionId))
        is RuntimeCommand.RetryPendingInput -> RuntimeResult.PendingInputRetried(state(), data.opt("revisionId") as? String)
        is RuntimeCommand.DeleteSession -> {
            val ids = data.getJSONArray("sessionIds")
            RuntimeResult.Deleted(List(ids.length()) { ids.getString(it) })
        }
        else -> null
    }
}

internal fun NativeLodyClient.workspaceCommand(workspaceId: String, action: String, payload: JSONObject = JSONObject()) {
    val command = JSONObject().put("domain", "workspace").put("workspace_id", workspaceId)
        .put("action", action).put("payload", payload)
    executeJson(JSONObject().put("schemaVersion", RustCloudRuntime.MOBILE_JSON_SCHEMA_VERSION)
        .put("command", command).toString())
}

internal fun NativeLodyClient.requestCatalog(workspaceId: String) {
    executeJson(runtimeEnvelope("requestCatalog", JSONObject().put("workspaceId", workspaceId)))
}
