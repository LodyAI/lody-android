package app.lody.android.runtime

import org.json.JSONArray
import org.json.JSONObject

/** Decode the shared runtime's projection, never carry org.json into feature code. */
internal object RuntimeProtocol {
    private val ValidEntryRoles = setOf("user", "assistant", "system")
    private val OwnerRevision = Regex("qr1:[0-9a-f]{64}")
    private val InputResults = setOf(
        "settled", "accepted", "steer_applied", "steer_waiting", "steer_confirming",
        "steer_rejected", "steer_unknown", "delivery_unknown",
    )
    private val GuideDeliveryStates = setOf("confirming", "waiting", "rejected", "unknown")
    private val ModelInfoMetadataKeys = arrayOf("modelId", "name", "thoughtLevel")
    private val TokenUsageMetadataKeys = arrayOf("inputTokens", "outputTokens", "reasoningOutputTokens", "cacheReadInputTokens", "cacheCreationInputTokens")

    private fun parsePromptSuggestions(raw: JSONArray?): List<PromptSuggestionEntry> {
        if (raw == null || raw.length() == 0) return emptyList()
        val limit = minOf(raw.length(), PromptSuggestionEntry.MAX_ENTRIES)
        val result = ArrayList<PromptSuggestionEntry>(limit)
        for (index in 0 until limit) {
            val item = raw.optJSONObject(index) ?: continue
            PromptSuggestionEntry.parse(
                machineId = item.opt("machineId") as? String,
                sessionId = item.opt("sessionId") as? String,
                text = item.opt("text") as? String,
            )?.let(result::add)
        }
        return result
    }

    fun capabilities(message: JSONObject): Set<String> {
        require(message.get("protocol") == 2)
        val result = strings(message.getJSONArray("capabilities")).toSet()
        require(result.containsAll(setOf("ping", "setActive", "probeSchema")))
        require(result.size <= 128 && result.all { it.length <= 80 })
        return result
    }
    fun synced(message: JSONObject): RuntimeEvent.Synced {
        val count = message.nonnegative("streams")
        require(count <= Int.MAX_VALUE)
        return RuntimeEvent.Synced(message.nonnegative("revision"), count.toInt())
    }

    fun event(message: JSONObject): RuntimeEvent? = when (val eventType = message.getString("type")) {
        "agentProvidersChanged" -> RuntimeEvent.ProvidersChanged(message.getString("machineId"))
        "agentRolesChanged" -> RuntimeEvent.RolesChanged
        "mcpCatalogChanged" -> RuntimeEvent.McpCatalogChanged
        "agentProviderRefreshProgress" -> RuntimeEvent.ProviderRefreshProgress(message.getString("machineId"), message.getString("id"),
            message.optString("modelName").ifBlank { message.getString("modelId") }, message.getInt("index"), message.getInt("total"))
        "agentProviderOperationProgress" -> RuntimeEvent.ProviderProgress(message.getString("machineId"), message.getString("id"), message.getString("status"), (message.opt("percent") as? Number)?.toFloat()?.takeIf { it.isFinite() }?.coerceIn(0f, 100f))
        "machinePresence" -> RuntimeEvent.PresenceUpdated(parseMachinePresence(message.optString("presence")))
        "promptSuggestions" -> RuntimeEvent.PromptSuggestionsUpdated(parsePromptSuggestions(message.optJSONArray("suggestions")))
        "creationOptionsChanged" -> RuntimeEvent.CreationChanged()
        "session", "sessionCache" -> {
            val envelope = JSONObject(message.getString("session"))
            require(envelope.getInt("v") == 1)
            if (envelope.optBoolean("overflow", false)) {
                val snapshot = SessionSnapshot(
                    id = message.text("sessionId"),
                    status = "offline",
                    messages = emptyList(),
                    sendReady = false,
                    controlReady = false,
                    overflow = true,
                )
                return if (eventType == "sessionCache") RuntimeEvent.SessionCached(snapshot) else RuntimeEvent.SessionUpdated(snapshot)
            }
            val rawEntries = envelope.getJSONArray("entries").objects()
            val explicitRepliedIds = mutableSetOf<String>()
            val repliedIds = mutableSetOf<String>()
            var precedingUserId: String? = null
            for (rawEntry in rawEntries) {
                when (rawEntry.text("role")) {
                    "user" -> precedingUserId = rawEntry.text("id").takeIf { it.isNotBlank() }
                    "assistant" -> {
                        val explicit = (rawEntry.opt("userTurnId") as? String)?.takeIf { it.isNotBlank() }
                        if (explicit != null) {
                            explicitRepliedIds += explicit
                            repliedIds += explicit
                        } else if (precedingUserId != null) {
                            repliedIds += precedingUserId
                        }
                    }
                }
            }
            val seenEntryIds = mutableSetOf<String>()
            val entries = rawEntries.mapIndexedNotNull { entryIndex, entry ->
                val role = entry.text("role")
                if (role !in ValidEntryRoles) return@mapIndexedNotNull null
                val rawEntryId = (entry.opt("id") as? String)?.takeIf { it.isNotBlank() } ?: "idx:$entryIndex"
                var entryId = rawEntryId
                if (!seenEntryIds.add(entryId)) {
                    var seq = entryIndex
                    entryId = "$rawEntryId#$seq"
                    while (!seenEntryIds.add(entryId)) {
                        seq += 1
                        entryId = "$rawEntryId#$seq"
                    }
                }
                val rawItems = entry.optJSONArray("items")?.objects().orEmpty()
                if (role == "system") {
                    val operations = rawItems.flatMap(OperationEvents::parse)
                    val proposals = rawItems.mapNotNull { ProposalEvents.parse(entryId, it) }
                    val notices = rawItems.mapNotNull(SystemNoticeEvents::parse)
                    return@mapIndexedNotNull if (operations.isEmpty() && proposals.isEmpty() && notices.isEmpty()) null else SessionMessage(
                        id = entryId, role = role, text = "", streaming = false, operations = operations, proposals = proposals,
                        notices = notices,
                    )
                }
                // A user turn's quotes arrive two ways: the runtime's Android adaptation adds
                // `quotes` when it can read the local replica, and upstream's `presentMessageText`
                // keeps the already-presented snapshot in the text with a `message_quote`
                // reference (start/end plus the snapshot as `quote`). Both become quote blocks so
                // the transcript never paints a snapshot as a reference chip.
                // Text and span offsets come from the same pass: a text item that follows a
                // proposed plan starts after the plan's markdown and the blank-line separator.
                val parts = ArrayList<String>()
                val references = ArrayList<MessageReference>()
                val quoteBlocks = ArrayList<MessageQuoteBlock>()
                var textOffset = 0
                for (item in rawItems) {
                    val type = item.optString("type")
                    val value = when (type) {
                        "text" -> item.optString("text")
                        "proposed_plan" -> item.optString("markdown").takeUnless { item.optString("status") == "cleared" }
                        else -> null
                    } ?: continue
                    if (parts.isNotEmpty()) textOffset += 2
                    if (type == "text") {
                        for (span in item.optJSONArray("references")?.objects().orEmpty()) {
                            val start = span.optInt("start", -1)
                            val end = span.optInt("end", -1)
                            if (start < 0 || end <= start || end > value.length) continue
                            // Upstream's presented text replaces a quote block with its snapshot
                            // and normally carries that snapshot as `quote`. Older projections
                            // drop the field: the span then covers either the incoming wire block
                            // or the presented snapshot itself.
                            val quote = when (span.optString("kind")) {
                                "message_quote" -> (span.opt("quote") as? String)?.takeIf { it.isNotBlank() }
                                    ?: if (span.optInt("quoteVersion", 0) == 1) {
                                        val range = value.substring(start, end)
                                        app.lody.android.chat.MessageQuotes.snapshotFromBlock(range) ?: range.takeIf { it.isNotBlank() }
                                    } else null
                                else -> null
                            }
                            if (quote != null) quoteBlocks += MessageQuoteBlock(start + textOffset, end + textOffset, quote)
                            else references += MessageReference(start + textOffset, end + textOffset)
                        }
                        for (quote in item.optJSONArray("quotes")?.objects().orEmpty()) {
                            val start = quote.optInt("start", -1)
                            val end = quote.optInt("end", -1)
                            val snapshot = quote.opt("snapshot") as? String
                            if (start >= 0 && end > start && end <= value.length && snapshot != null)
                                quoteBlocks += MessageQuoteBlock(start + textOffset, end + textOffset, snapshot)
                        }
                    }
                    parts += value
                    textOffset += value.length
                }
                val text = parts.joinToString("\n\n")
                val quotes = if (role != "user") emptyList() else quoteBlocks.distinctBy { it.start to it.end }.sortedBy { it.start }
                val items = rawItems.mapNotNull { turnItem(it, entryId) }
                val files = entry.optJSONArray("fileDiffs")?.objects()?.mapNotNull { file ->
                    val path = file.optString("path").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    FileChange(path, file.optInt("add"), file.optInt("del"))
                }.orEmpty().distinctBy { it.path }
                val attachments = if (role != "user") emptyList() else attachments(rawItems)
                val entryStatus = entry.optString("status")
                val versioned = role == "user" && entry.has("inputRevision")
                val revision = if (versioned) entry.optString("inputRevision") else null
                val result = if (revision?.matches(OwnerRevision) == true) {
                    (entry.opt("inputResult") as? String)?.takeIf { it in InputResults }
                } else null
                val guideDelivery = if (role == "user" && (!versioned || result != null)) {
                    (entry.opt("delivery") as? String)?.takeIf { it in GuideDeliveryStates }
                } else null
                // A linked answer may have been synced ahead of the control
                // document. Only the runtime's bound proof can deliver a revision.
                val delivered = if (versioned) {
                    result in setOf("steer_applied", "settled") && entry.optBoolean("delivered")
                } else role == "user" && (
                    entry.optBoolean("delivered", false) ||
                    entry.optString("delivery") == "accepted" ||
                    (entryStatus == "pending" && rawEntryId in repliedIds) ||
                    (entryStatus == "pending_apply" && rawEntryId in explicitRepliedIds)
                )
                val endedAt = (entry.opt("endedAt") as? Number)?.toLong()
                val finished = entry.optBoolean("finished", true) || endedAt != null
                val streaming = role == "assistant" && !finished
                // An unfinished assistant turn still represents live server work before its first item arrives.
                if (text.isBlank() && !streaming && (if (role == "user") attachments.isEmpty() else items.isEmpty() && files.isEmpty())) null else SessionMessage(
                    id = entryId,
                    role = role,
                    text = text,
                    references = references,
                    quotes = quotes,
                    streaming = streaming,
                    timestamp = (entry.opt("timestamp") as? String)?.takeIf { it.isNotBlank() },
                    status = entryStatus,
                    delivered = delivered,
                    userId = (entry.opt("userId") as? String)?.takeIf { it.isNotBlank() },
                    authorKind = (entry.opt("authorKind") as? String)?.takeIf { it.isNotBlank() },
                    author = entry.optJSONObject("author")?.let(::parseMessageAuthor),
                    startedAt = (entry.opt("startedAt") as? Number)?.toLong(),
                    endedAt = endedAt,
                    permissionWaitMs = (entry.opt("permissionWaitMs") as? Number)?.toLong()?.coerceAtLeast(0) ?: 0,
                    metadata = run {
                        val modelInfo = entry.optJSONObject("modelInfo")
                        val inputConfig = entry.optJSONObject("inputConfig")
                        val tokenUsage = entry.optJSONObject("tokenUsage")
                        if (modelInfo == null && inputConfig == null && tokenUsage == null) {
                            emptyMap()
                        } else {
                            buildMap {
                                modelInfo?.let { info ->
                                    for (key in ModelInfoMetadataKeys) {
                                        (info.opt(key) as? String)?.takeIf { it.isNotBlank() }?.let { put(key, it) }
                                    }
                                }
                                inputConfig?.let { info -> (info.opt("modeId") as? String)?.let { put("modeId", it) } }
                                tokenUsage?.let { usage ->
                                    for (key in TokenUsageMetadataKeys) {
                                        (usage.opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0 && it % 1 == 0.0 }?.let { put(key, it.toLong().toString()) }
                                    }
                                }
                            }
                        }
                    },
                    model = entry.optJSONObject("modelInfo")?.let { info -> info.optString("name").ifBlank { info.optString("modelId") }.ifBlank { null } },
                    items = if (role == "assistant") items else emptyList(),
                    files = if (role == "assistant") files else emptyList(),
                    attachments = attachments,
                    userTurnId = (entry.opt("userTurnId") as? String)?.takeIf { it.isNotBlank() },
                    guideDelivery = guideDelivery,
                    inputRevision = revision,
                    inputResult = result,
                    inputTarget = if (result != null) entry.optionalNonBlankString("inputTarget") else null,
                )
            }
            val composer = envelope.optJSONObject("composer")?.let { value ->
                fun field(key: String) = (value.opt(key) as? String)?.takeIf { it.isNotBlank() }
                val options = value.optJSONObject("configOptionValues")?.let { values ->
                    values.keys().asSequence().mapNotNull { key -> (values.get(key) as? String ?: values.get(key) as? Boolean)?.let { key to it } }.toMap()
                }.orEmpty()
                val mcpServerIds = value.optJSONArray("mcpServerIds")?.let { arr ->
                    (0 until arr.length()).mapNotNull { (arr.opt(it) as? String)?.takeIf { id -> id.isNotBlank() } }
                }
                RunChoice(
                    field("modelId"), field("modeId"), field("effort"), options,
                    agentRoleId = field("agentRoleId"), roleKnown = value.has("agentRoleId"),
                    mcpServerIds = mcpServerIds,
                    pendingAgentConfigId = field("pendingAgentConfigId"),
                )
            }
            val queuedMessages = envelope.optJSONArray("queuedMessages")?.objects()?.mapNotNull { item ->
                val cid = (item.opt("cid") as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val itemId = (item.opt("id") as? String)?.takeIf { it.isNotBlank() } ?: cid
                val task = item.optString("task")
                val displayText = item.optString("displayText").ifEmpty { task }
                val editText = item.optString("editText").ifEmpty { task }
                val quotes = item.optJSONArray("quotes")?.objects()?.mapNotNull { q ->
                    val qid = (q.opt("id") as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val qtext = (q.opt("text") as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    QueuedQuote(qid, qtext, q.optString("comment"))
                }.orEmpty()
                val attachments = item.optJSONArray("attachments")?.objects()?.mapNotNull { att ->
                    val editId = (att.opt("editId") as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val type = (att.opt("type") as? String)?.takeIf { it.isNotBlank() } ?: "file"
                    QueuedAttachment(
                        editId = editId,
                        type = type,
                        fileName = (att.opt("fileName") as? String)?.takeIf { it.isNotBlank() },
                        imageId = (att.opt("imageId") as? String)?.takeIf { it.isNotBlank() },
                        fileId = (att.opt("fileId") as? String)?.takeIf { it.isNotBlank() },
                        mimeType = (att.opt("mimeType") as? String)?.takeIf { it.isNotBlank() },
                        sizeBytes = (att.opt("sizeBytes") as? Number)?.toLong(),
                        storageSessionId = (att.opt("storageSessionId") as? String)?.takeIf { it.isNotBlank() },
                        path = (att.opt("path") as? String)?.takeIf { it.isNotBlank() },
                        lineNumber = (att.opt("lineNumber") as? Number)?.toInt(),
                        savedReference = att.toString(),
                    )
                }.orEmpty()
                val runConfig = item.optJSONObject("runConfig")?.let { rc ->
                    fun rcField(key: String) = (rc.opt(key) as? String)?.takeIf { it.isNotBlank() }
                    val rcOptions = rc.optJSONObject("configOptionValues")?.let { values ->
                        values.keys().asSequence().mapNotNull { key ->
                            val value = values.opt(key)
                            if (value is String || value is Boolean) key to value else null
                        }.toMap()
                    }.orEmpty()
                    QueuedRunConfig(
                        modelId = rcField("modelId"),
                        modeId = rcField("modeId"),
                        effort = rcField("effort"),
                        configOptionValues = rcOptions,
                        agentRoleId = rcField("agentRoleId"),
                        roleKnown = rc.has("agentRoleId"),
                        agentRoleName = rcField("agentRoleName"),
                    )
                }
                QueuedMessage(
                    cid = cid,
                    revision = item.optionalNonBlankString("revision"),
                    id = itemId,
                    task = task,
                    displayText = displayText,
                    editText = editText,
                    quotes = quotes,
                    attachments = attachments,
                    userId = (item.opt("userId") as? String)?.takeIf { it.isNotBlank() },
                    userName = (item.opt("userName") as? String)?.takeIf { it.isNotBlank() },
                    timestamp = (item.opt("timestamp") as? String)?.takeIf { it.isNotBlank() },
                    paused = item.optBoolean("paused"),
                    isEditing = item.optBoolean("isEditing"),
                    editingStartedAt = (item.opt("editingStartedAt") as? Number)?.toLong(),
                    steering = item.optBoolean("steering"),
                    canSteer = if (item.has("canSteer")) item.optBoolean("canSteer") else true,
                    runConfig = runConfig,
                )
            }.orEmpty()
            val status = envelope.text("status")
            val liveStatus = envelope.optJSONObject("liveStatus")?.let { raw ->
                val type = (raw.opt("type") as? String)?.takeIf { it.isNotBlank() } ?: return@let null
                LiveSessionStatus(
                    type = type,
                    stage = (raw.opt("stage") as? String)?.takeIf { it.isNotBlank() },
                    detail = (raw.opt("detail") as? String)?.trim()?.takeIf { it.isNotEmpty() },
                    phase = (raw.opt("phase") as? String)?.takeIf { it.isNotBlank() },
                    activity = (raw.opt("activity") as? String)?.takeIf { it.isNotBlank() },
                )
            }
            val snapshot = SessionSnapshot(
                id = message.text("sessionId"),
                status = status,
                messages = entries,
                queuedMessages = queuedMessages,
                composer = composer,
                usage = SessionUsageJson.parse(envelope.optJSONObject("usage")),
                preview = PreviewJson.summary(envelope.optJSONObject("preview")),
                historyHasMore = envelope.optBoolean("historyHasMore"),
                historyLoading = envelope.optBoolean("historyLoading"),
                billableTurnCount = (envelope.opt("billableTurnCount") as? Number)?.toInt()?.takeIf { it >= 0 },
                sendReady = (envelope.opt("sendReady") as? Boolean) ?: (status == "live"),
                controlReady = (envelope.opt("controlReady") as? Boolean) ?: (status == "live"),
                historySync = envelope.optJSONObject("historySync")?.let(::historySync),
                historyStart = (message.opt("historyStart") as? Number)?.toInt()?.takeIf { it >= 0 },
                historyAnchorId = (message.opt("historyAnchorId") as? String)?.takeIf { it.isNotBlank() },
                composerTurnKey = (envelope.opt("composerTurnKey") as? String)?.takeIf { it.isNotBlank() },
                liveStatus = liveStatus,
            )
            if (eventType == "sessionCache") RuntimeEvent.SessionCached(snapshot) else RuntimeEvent.SessionUpdated(snapshot)
        }
        "catalog" -> {
            val catalog = JSONObject(message.get("catalog") as String)
            RuntimeEvent.CatalogUpdated(CatalogJson.snapshot(
                message.nonnegative("revision"), catalog,
                catalog.getJSONArray("projects").objects().map(CatalogJson::project),
                catalog.getJSONArray("sessions").objects().map(CatalogJson::session),
            ))
        }
        "synced" -> synced(message)
        "syncError" -> {
            val reason = message.optString("reason")
            RuntimeEvent.SyncFailed(if (reason in setOf("catalog_limit", "stream_closed", "stalled_cursor", "network_or_auth")) reason else "sync_failed")
        }
        // `networkStatus` is the Android bridge's per-read transport report (the iOS contract has
        // no such event). The meta/catalog watcher keeps retrying and reports a real sync failure
        // through `syncError`; treating a transient read failure as SyncFailed latched the Home
        // pill on "Connecting" until a later catalog revision, long after the read recovered.
        "grant" -> RuntimeEvent.GrantRequested
        "machineToken" -> RuntimeEvent.MachineTokenRequested(message.getString("requestId"), message.getString("operation"), message.getString("intent"))
        "todayPageUpdated" -> RuntimeEvent.TodayPageUpdated(TodayJson.page(message))
        "todayDatesChanged" -> RuntimeEvent.TodayDatesChanged(
            message.getString("workspaceId"),
            message.getString("userId"),
            TodayJson.listDates(message),
        )
        else -> null
    }
    private fun historySync(value: JSONObject): RoostHistorySync? {
        val source = RoostHistorySync.Source.entries.firstOrNull {
            it.name.equals(value.optString("source"), ignoreCase = true)
        } ?: return null
        val phase = RoostHistorySync.Phase.entries.firstOrNull {
            it.wireValue == value.optString("phase")
        } ?: return null
        return RoostHistorySync(
            source,
            phase,
            (value.opt("httpStatus") as? Number)?.toInt()?.takeIf { it in 100..599 },
            value.optBoolean("writeBlocked"),
        )
    }
    fun schema(message: JSONObject): RuntimeResult.Schema {
        val trials = message.getJSONObject("creationOptionsTrial")
        return RuntimeResult.Schema(message.getJSONObject("machines").keys().asSequence().toSet(), trials.keys().asSequence().associateWith { trials.text(it) })
    }
    private fun JSONObject.optionalNonBlankString(key: String): String? =
        (opt(key) as? String)?.takeIf { it.isNotBlank() }

    /** Upstream `turnDiff` / `fileDiff`: `ok` with both sides (and optional paging), or `unavailable` with a reason. */
    fun diff(json: JSONObject): FileDiff {
        // A missing side (file added or deleted) is empty text; binary or oversized is no text.
        fun side(key: String): String? {
            val side = json.optJSONObject(key) ?: return null
            return when (side.optString("kind")) {
                "text" -> side.optString("text")
                "missing" -> ""
                else -> null
            }
        }
        val ok = json.optString("status") == "ok"
        val tooLarge = ok && listOf("old", "new").any { json.optJSONObject(it)?.optString("kind") == "too_large" }
        return FileDiff(
            path = json.optString("path"),
            oldText = if (ok) side("old") else null,
            newText = if (ok) side("new") else null,
            added = (json.opt("add") as? Number)?.toInt(),
            removed = (json.opt("del") as? Number)?.toInt(),
            unavailable = if (ok) null else json.optString("reason").ifBlank { "unavailable" },
            base = json.optString("base").ifBlank { null },
            tooLarge = tooLarge,
            nextCursor = if (ok) json.optionalNonBlankString("nextCursor") else null,
            coverage = if (ok) CodeCollabCoverage.fromWire(json.optionalNonBlankString("coverage")) else null,
            truncated = ok && json.optBoolean("truncated"),
        )
    }

    /** Upstream `workspaceChanges`: the working tree's files, or why they are unavailable. */
    fun workspaceChanges(json: JSONObject): WorkspaceChanges {
        if (json.optString("status") != "ok") return WorkspaceChanges.Unavailable(json.optString("reason").ifBlank { "unavailable" })
        val array = json.optJSONArray("files") ?: throw IllegalArgumentException("invalid_workspace_changes")
        val files = (0 until array.length()).mapNotNull { index ->
            val file = array.optJSONObject(index) ?: return@mapNotNull null
            val path = file.optString("path")
            if (path.isEmpty()) return@mapNotNull null
            WorkspaceChange(
                path = path,
                added = (file.opt("add") as? Number)?.toInt(),
                removed = (file.opt("del") as? Number)?.toInt(),
                kind = file.optString("kind").ifBlank { null },
            )
        }
        return WorkspaceChanges.Ready(
            files = files,
            nextCursor = json.optionalNonBlankString("nextCursor"),
            coverage = CodeCollabCoverage.fromWire(json.optionalNonBlankString("coverage")),
            truncated = json.optBoolean("truncated"),
        )
    }

    /** Upstream `listDir`, leniently: malformed entries are dropped, folders first, then by name. */
    fun directory(json: JSONObject): DirectoryListing {
        val array = json.optJSONArray("entries") ?: throw IllegalArgumentException("invalid_directory")
        val entries = (0 until array.length()).mapNotNull { index ->
            val entry = array.optJSONObject(index) ?: return@mapNotNull null
            val name = entry.optString("name")
            val type = entry.optString("type")
            if (name.isBlank() || name == "." || name == ".." || '/' in name || type !in setOf("file", "directory")) null
            else DirectoryEntry(name, type == "directory")
        }.sortedWith(compareBy<DirectoryEntry> { !it.directory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        return DirectoryListing(
            entries = entries,
            truncated = json.optBoolean("truncated"),
            nextCursor = json.optionalNonBlankString("nextCursor"),
            coverage = CodeCollabCoverage.fromWire(json.optionalNonBlankString("coverage")),
        )
    }

    /** Upstream `readFile`: text, binary (base64 body and MIME type), or the computer's error code. */
    fun file(json: JSONObject, requested: String): FileContent {
        val path = json.optString("path").ifBlank { requested }
        val bytes = (json.opt("bytes") as? Number)?.toLong() ?: 0L
        return when {
            json.optString("status") != "ok" -> FileContent.Failed(path, json.optString("code").ifBlank { "read_failed" })
            json.optString("kind") == "text" && json.has("text") -> FileContent.Text(path, json.optString("text"), bytes)
            json.optString("kind") == "binary" -> FileContent.Binary(path, bytes, json.optString("mimeType").ifBlank { null }, json.optString("base64"))
            else -> FileContent.Failed(path, "read_failed")
        }
    }

    /** Upstream `readFileChunk`: one 512 KiB base64 chunk with revision/size metadata, or error code. */
    fun fileChunk(json: JSONObject, requested: String): FileChunk {
        val path = json.optString("path").ifBlank { requested }
        if (json.optString("status") != "ok") {
            return FileChunk.Failed(path, json.optString("code").ifBlank { "read_failed" })
        }
        val revision = json.optString("revision")
        val sizeBytes = (json.opt("sizeBytes") as? Number)?.toLong() ?: -1L
        val offset = (json.opt("offset") as? Number)?.toLong() ?: -1L
        if (revision.isBlank() || sizeBytes < 0L || offset < 0L || !json.has("data")) {
            return FileChunk.Failed(path, "decode_error")
        }
        return FileChunk.Ok(path, revision, sizeBytes, offset, json.optString("data"))
    }

    /** Upstream `conversationShareMessages`: persisted prose turns and caption metadata. */
    fun conversationShare(json: JSONObject): ConversationShareData {
        val items = json.optJSONArray("messages")?.objects().orEmpty().mapNotNull { item ->
            val id = item.optString("id")
            val role = item.optString("role")
            val text = item.optString("text")
            if (id.isBlank() || role !in setOf("user", "assistant") || text.isBlank()) return@mapNotNull null
            val references = item.optJSONArray("references")?.objects().orEmpty().mapNotNull { ref ->
                val start = (ref.opt("start") as? Number)?.toInt() ?: return@mapNotNull null
                val end = (ref.opt("end") as? Number)?.toInt() ?: return@mapNotNull null
                val rawKind = ref.optString("kind")
                if (start < 0 || end <= start || end > text.length || rawKind.isBlank()) return@mapNotNull null
                if (rawKind == "quote" || rawKind == "message_quote") {
                    val range = text.substring(start, end)
                    val snapshot = (ref.opt("quote") as? String)?.takeIf { it.isNotBlank() }
                        ?: (if (rawKind == "quote") ref.optString("label").takeIf { it.isNotBlank() } else null)
                        ?: app.lody.android.chat.MessageQuotes.snapshotFromBlock(range)
                        ?: range.takeIf { it.isNotBlank() }
                        ?: return@mapNotNull null
                    ShareCardReference(start, end, "quote", snapshot)
                } else {
                    ShareCardReference(start, end, "mention", ref.optString("label"))
                }
            }
            ShareCardMessage(
                id = id,
                role = role,
                text = text,
                references = references,
                estimatedTokens = ((item.opt("estimatedTokens") as? Number)?.toLong() ?: 0L).coerceAtLeast(0L),
                modelName = (item.opt("modelName") as? String)?.takeIf { it.isNotBlank() },
                userTurnId = (item.opt("userTurnId") as? String)?.takeIf { it.isNotBlank() },
            )
        }
        return ConversationShareData(
            messages = items,
            title = json.optString("title"),
            createdAt = ((json.opt("createdAt") as? Number)?.toLong() ?: 0L).coerceAtLeast(0L),
            cliType = (json.opt("cliType") as? String)?.takeIf { it.isNotBlank() },
            agentType = (json.opt("agentType") as? String)?.takeIf { it.isNotBlank() },
            agentName = (json.opt("agentName") as? String)?.takeIf { it.isNotBlank() },
        )
    }

    /** Upstream `itemDetail` blocks (`terminal_command` / `terminal_output` / `diff` / `text` / …), leniently. */
    fun detail(json: JSONObject): StepDetail {
        val parsedBlocks = json.optJSONArray("blocks")?.objects().orEmpty().mapNotNull { block ->
            val command = block.optString("command").takeIf { it.isNotBlank() }?.let { text ->
                val args = block.optJSONArray("args")?.let { array -> (0 until array.length()).map { array.optString(it) } }.orEmpty()
                (listOf(text) + args).joinToString(" ")
            }
            val content = block.optJSONObject("content")
            when {
                block.optString("type") == "diff" -> StepBlock.Diff(block.optString("path"), block.optString("oldText"), block.optString("newText"))
                command != null -> StepBlock.Command(command, block.optString("cwd").ifBlank { null })
                block.has("output") -> StepBlock.Output(
                    block.optString("output"),
                    block.optJSONObject("exitStatus")?.let { (it.opt("exitCode") as? Number)?.toInt() },
                )
                block.optString("type") == "content" && content?.optString("type") == "image" ->
                    decodeToolImage(
                        mimeType = content.opt("mimeType") as? String,
                        data = content.opt("data") as? String,
                        uri = content.opt("uri") as? String,
                    )
                else -> (block.optString("text").ifBlank { content?.optString("text").orEmpty() })
                    .takeIf { it.isNotBlank() }?.let { StepBlock.Text(it) }
            }
        }.toMutableList()
        val rawInputValue = json.opt("rawInput")?.takeUnless { it === JSONObject.NULL }
        val rawInputText = formatDetailValue(rawInputValue)
        if (parsedBlocks.none { it is StepBlock.Command || it is StepBlock.Code } && rawInputValue is JSONObject) {
            val rawCommand = (rawInputValue.opt("command") as? String)?.trim()?.takeIf { it.isNotEmpty() }
            val rawCode = (rawInputValue.opt("code") as? String)?.trim()?.takeIf { it.isNotEmpty() }
            when {
                rawCommand != null -> parsedBlocks.add(0, StepBlock.Command(rawCommand, (rawInputValue.opt("cwd") as? String)?.ifBlank { null }))
                rawCode != null -> parsedBlocks.add(0, StepBlock.Code(rawCode))
            }
        }
        val rawOutputValue = json.opt("rawOutput")?.takeUnless { it === JSONObject.NULL }
        val rawOutputText = formatDetailValue(rawOutputValue)
        if (!rawOutputText.isNullOrBlank()) {
            val alreadyShown = parsedBlocks.any { block ->
                (block is StepBlock.Output && block.text.trim() == rawOutputText.trim()) ||
                    (block is StepBlock.Text && block.text.trim() == rawOutputText.trim())
            }
            if (!alreadyShown) parsedBlocks += StepBlock.Text(rawOutputText)
        }
        // A settled question's answers; the decision itself travels on the step's summary.
        return StepDetail(
            parsedBlocks,
            json.optBoolean("truncated"),
            answers = answers(json.optJSONObject("outcome")),
            rawInput = rawInputText,
        )
    }

    private fun formatDetailValue(value: Any?): String? = when (value) {
        null, JSONObject.NULL -> null
        is String -> value.trim().takeIf { it.isNotEmpty() }
        is JSONObject -> runCatching { value.toString(2) }.getOrNull()?.takeIf { it.isNotBlank() }
        is JSONArray -> runCatching { value.toString(2) }.getOrNull()?.takeIf { it.isNotBlank() }
        else -> value.toString().trim().takeIf { it.isNotEmpty() }
    }

    /** One upstream `ItemSummary`, leniently: unknown types and malformed fields are dropped. */
    private fun turnItem(item: JSONObject, entryId: String = ""): TurnItem? {
        val id = item.optString("itemId").ifEmpty { return null }
        return when (item.optString("type")) {
            "text" -> item.optString("text").takeIf { it.isNotBlank() }?.let { TurnItem.Text(id, it) }
            "thought" -> item.optString("text").takeIf { it.isNotBlank() }?.let { TurnItem.Thought(id, it) }
            "tool_call" -> if (item.optString("activityKind") == "context_compaction") TurnItem.Compaction(id, item.optString("status")) else TurnItem.Tool(
                id,
                kind = item.optString("kind"),
                title = item.optString("title"),
                status = item.optString("status"),
                path = item.optString("path").ifEmpty { null },
                added = (item.opt("added") as? Number)?.toInt(),
                removed = (item.opt("removed") as? Number)?.toInt(),
                awaitingPermission = item.optJSONObject("permission")?.optBoolean("pending") == true,
                hasDetail = item.optBoolean("hasDetail"),
                plan = (item.opt("plan") as? String)?.takeIf { it.isNotBlank() && item.optString("kind") == "switch_mode" },
                permission = item.optJSONObject("permission")?.let(::permission),
            )
            "proposed_plan" -> item.optString("markdown").takeIf { it.isNotBlank() && item.optString("status") != "cleared" }
                ?.let {
                    val planStatus = item.optString("status").ifEmpty { "completed" }
                    val isLatest = if (item.has("isLatest") && !item.isNull("isLatest")) item.optBoolean("isLatest") else null
                    val turnId = (item.opt("turnId") as? String)?.takeIf { id -> id.isNotBlank() }
                    TurnItem.ProposedPlan(
                        id = id,
                        markdown = it,
                        streaming = planStatus == "delta",
                        status = planStatus,
                        isLatest = isLatest,
                        turnId = turnId,
                    )
                }
            "plan" -> item.optJSONArray("entries")?.objects()?.map { it.optString("content") to it.optString("status") }
                ?.takeIf { it.isNotEmpty() }?.let { TurnItem.Checklist(id, it) }
            "subagent_task" -> {
                if (item.optBoolean("skipTranscript")) return null
                val run = item.optJSONObject("run")
                val steps = run?.optJSONArray("items")?.objects().orEmpty().mapNotNull { turnItem(it, entryId) }
                // The run's own state can say cancelled or unknown; the legacy status cannot (web).
                val state = run?.optString("state")?.takeIf { it.isNotBlank() } ?: when (item.optString("status")) {
                    "in_progress" -> "running"
                    "" -> "pending"
                    else -> item.optString("status")
                }
                val latestFromSteps = steps.asReversed().firstNotNullOfOrNull { step ->
                    when (step) {
                        is TurnItem.Tool -> step.title.replace("`", "").trim().takeIf { it.isNotEmpty() }
                        is TurnItem.Text -> step.text.lineSequence().toList().asReversed().firstNotNullOfOrNull { line ->
                            line.replace(Regex("^[\\s#>*\\-+]+"), "").trim().takeIf { it.isNotEmpty() }
                        }
                        else -> null
                    }
                }.orEmpty()
                val latest = latestFromSteps
                    .ifBlank { item.optString("progressSummary").trim() }
                    .ifBlank { item.optString("lastToolName").trim() }
                val startedAt = (item.opt("startedAtEpochSeconds") as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0.0 }
                val endedAt = (item.opt("endedAtEpochSeconds") as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0.0 }
                val modelId = (item.opt("modelId") as? String)?.trim()?.takeIf { it.isNotEmpty() }
                val reasoningEffort = (item.opt("reasoningEffort") as? String)?.trim()?.takeIf { it.isNotEmpty() }
                val totalTokens = (item.opt("totalTokens") as? Number)?.toLong()?.takeIf { it >= 0L }
                val toolCallCount = (item.opt("toolCallCount") as? Number)?.toInt()?.takeIf { it >= 0 }
                val rawActor = item.optString("actor").trim()
                TurnItem.Task(
                    id,
                    actor = if (rawActor == "local_bash") "Bash" else rawActor,
                    description = item.optString("description"),
                    state = state,
                    latest = latest.trim(),
                    result = item.optString("summary").ifBlank { item.optString("error") }.trim(),
                    background = item.optBoolean("isBackgrounded"),
                    steps = steps,
                    group = if (item.optString("group") == "tasks") "tasks" else "subagents",
                    startedAtEpochSeconds = startedAt,
                    endedAtEpochSeconds = endedAt,
                    modelId = modelId,
                    reasoningEffort = reasoningEffort,
                    totalTokens = totalTokens,
                    toolCallCount = toolCallCount,
                )
            }
            "image", "image_group" -> {
                val raw = if (item.optString("type") == "image") listOfNotNull(item.optJSONObject("image"))
                else item.optJSONArray("images")?.objects().orEmpty()
                raw.mapNotNull(::turnImage).takeIf { it.isNotEmpty() }?.let { TurnItem.Images(id, it) }
            }
            "file" -> item.optJSONObject("file")?.let { file ->
                TurnItem.File(
                    id,
                    fileName = file.optString("fileName").ifBlank { "file" },
                    mimeType = (file.opt("mimeType") as? String)?.takeIf { it.isNotBlank() },
                    sizeBytes = (file.opt("sizeBytes") as? Number)?.toLong()?.takeIf { it >= 0 },
                    fileId = file.optString("id"),
                    storageSessionId = (file.opt("storageSessionId") as? String)?.takeIf { it.isNotBlank() },
                    transport = (file.opt("transport") as? String)?.takeIf { it.isNotBlank() },
                    encryption = app.lody.android.e2ee.E2eeAttachmentManifest.fromJson(file.optJSONObject("encryption")),
                )
            }
            "bot_message" -> {
                val messageId = (item.opt("id") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: id
                val body = item.optString("body")
                val images = item.optJSONArray("images")?.objects().orEmpty().mapNotNull(::turnImage)
                val files = item.optJSONArray("files")?.objects().orEmpty().mapIndexedNotNull { index, file ->
                    val fileId = file.optString("id")
                    if (fileId.isBlank()) return@mapIndexedNotNull null
                    TurnItem.File(
                        id = "$id:file:$index",
                        fileName = file.optString("fileName").ifBlank { "file" },
                        mimeType = (file.opt("mimeType") as? String)?.takeIf { it.isNotBlank() },
                        sizeBytes = (file.opt("sizeBytes") as? Number)?.toLong()?.takeIf { it >= 0 },
                        fileId = fileId,
                        storageSessionId = (file.opt("storageSessionId") as? String)?.takeIf { it.isNotBlank() },
                        transport = (file.opt("transport") as? String)?.takeIf { it.isNotBlank() },
                        encryption = app.lody.android.e2ee.E2eeAttachmentManifest.fromJson(file.optJSONObject("encryption")),
                    )
                }
                val replyTo = item.optJSONObject("replyTo")?.let(::parseBotReply)
                val linkedSessionIds = item.optJSONArray("linkedSessionIds")?.let { arr ->
                    (0 until arr.length()).mapNotNull { (arr.opt(it) as? String)?.trim()?.takeIf(String::isNotEmpty) }
                }.orEmpty()
                val card = item.optJSONObject("card")?.let(::parseBotCard)
                val resolutions = parseBotActionResolutions(item.optJSONObject("actionResolutions"))
                val createdAt = (item.opt("createdAt") as? Number)?.toLong()?.takeIf { it > 0L }
                TurnItem.BotMessage(
                    id = id,
                    messageId = messageId,
                    body = body,
                    images = images,
                    files = files,
                    replyTo = replyTo,
                    linkedSessionIds = linkedSessionIds,
                    card = card,
                    actionResolutions = resolutions,
                    createdAt = createdAt,
                )
            }
            "bot_reaction" -> {
                val emoji = (item.opt("emoji") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
                TurnItem.BotReaction(
                    id = id,
                    emoji = emoji,
                    targetTurnId = (item.opt("targetTurnId") as? String)?.trim()?.takeIf { it.isNotEmpty() },
                    createdAt = (item.opt("createdAt") as? Number)?.toLong()?.takeIf { it > 0L },
                )
            }
            "bot_status" -> {
                TurnItem.BotStatus(
                    id = id,
                    status = item.optString("status").trim(),
                    updatedAt = (item.opt("updatedAt") as? Number)?.toLong()?.takeIf { it > 0L },
                )
            }
            "system_notice" -> {
                val proposal = entryId.takeIf { it.isNotEmpty() }?.let { ProposalEvents.parse(it, item) }
                if (proposal != null) {
                    TurnItem.Proposal(id, proposal)
                } else {
                    // A notice folded into a turn reads as one line; web renders no unknown or unnamed notice there.
                    when (val notice = SystemNoticeEvents.parse(item)) {
                        is SystemNotice.Failure -> TurnItem.Notice(id, notice.message ?: notice.reason ?: "chat_failed", failure = true)
                        is SystemNotice.Warning -> TurnItem.Notice(id, notice.message, failure = false)
                        is SystemNotice.BotCollabRequest, is SystemNotice.BotTriggerReceipt -> TurnItem.BotNotice(id, notice)
                        else -> null
                    }
                }
            }
            else -> null
        }
    }

    internal fun parseBotReply(json: JSONObject): BotReplyRef? {
        val targetKind = (json.opt("targetKind") as? String)?.takeIf { it == "user_turn" || it == "bot_bubble" } ?: return null
        val turnId = (json.opt("turnId") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val bubbleId = if (targetKind == "bot_bubble") (json.opt("bubbleId") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return null else null
        val threadRootId = (json.opt("threadRootId") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val author = (json.opt("author") as? String)?.takeIf { it == "user" || it == "bot" } ?: return null
        return BotReplyRef(
            targetKind = targetKind,
            turnId = turnId,
            bubbleId = bubbleId,
            threadRootId = threadRootId,
            author = author,
            previewText = json.optString("previewText"),
        )
    }

    internal fun parseBotCard(json: JSONObject): BotProactiveCard? {
        val title = (json.opt("title") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val actions = json.optJSONArray("actions")?.objects().orEmpty().mapNotNull { action ->
            val actionId = (action.opt("id") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val label = (action.opt("label") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val intentKind = (action.opt("intentKind") as? String)?.takeIf {
                it == "client_command" || it == "session_dispatch" || it == "bot_prompt"
            } ?: return@mapNotNull null
            BotActionItem(
                id = actionId,
                label = label,
                description = (action.opt("description") as? String)?.trim()?.takeIf { it.isNotEmpty() },
                tone = (action.opt("tone") as? String)?.takeIf { it == "primary" || it == "default" || it == "danger" },
                icon = (action.opt("icon") as? String)?.trim()?.takeIf { it.isNotEmpty() },
                intentKind = intentKind,
                command = (action.opt("command") as? String)?.trim()?.takeIf { it.isNotEmpty() },
                sessionId = (action.opt("sessionId") as? String)?.trim()?.takeIf { it.isNotEmpty() },
                prompt = (action.opt("prompt") as? String)?.trim()?.takeIf { it.isNotEmpty() },
                mode = (action.opt("mode") as? String)?.takeIf { it == "send" || it == "prefill" },
            )
        }
        return BotProactiveCard(
            kind = (json.opt("kind") as? String)?.takeIf { it in setOf("next_step", "decision", "review_ready", "handoff") },
            title = title,
            summary = (json.opt("summary") as? String)?.trim()?.takeIf { it.isNotEmpty() },
            workItemId = (json.opt("workItemId") as? String)?.trim()?.takeIf { it.isNotEmpty() },
            actions = actions,
        )
    }

    internal fun parseBotActionResolutions(json: JSONObject?): Map<String, BotActionResolution> {
        if (json == null) return emptyMap()
        val out = LinkedHashMap<String, BotActionResolution>()
        json.keys().forEach { key ->
            val entry = json.optJSONObject(key) ?: return@forEach
            val status = (entry.opt("status") as? String)?.takeIf { it == "executed" || it == "dismissed" } ?: return@forEach
            val resolvedAt = (entry.opt("resolvedAt") as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
            val summary = (entry.opt("summary") as? String)?.trim()?.takeIf { it.isNotEmpty() }
            out[key] = BotActionResolution(status = status, resolvedAt = resolvedAt, summary = summary)
        }
        return out
    }
    /** A tool step's `permission` summary; options without an id or name are dropped. */
    private fun permission(json: JSONObject): ToolPermission? {
        val requestId = json.optString("requestId").ifEmpty { return null }
        val options = json.optJSONArray("options")?.let { array ->
            (0 until array.length()).mapNotNull { array.optJSONObject(it) }.mapNotNull { option ->
                val optionId = option.optString("optionId").ifEmpty { return@mapNotNull null }
                val name = option.optString("name").trim().ifEmpty { return@mapNotNull null }
                PermissionOption(optionId, name, (option.opt("kind") as? String)?.takeIf { it.isNotBlank() })
            }
        }.orEmpty()
        val question = json.optString("kind") == "ask_user_question"
        return ToolPermission(
            requestId, json.optBoolean("pending"), options, question, if (question) questions(json.opt("questionMeta")) else null,
            chosenOptionId = (json.opt("chosenOptionId") as? String)?.ifEmpty { null },
            withdrawn = json.optBoolean("withdrawn"),
        )
    }

    /**
     * The runtime's normalized `questionMeta`, strictly: anything malformed (no questions, a
     * question without header or text, an option without a label) is null, so the request fails
     * closed as not answerable here rather than guessed at.
     */
    internal fun questions(value: Any?): QuestionMeta? {
        val json = value as? JSONObject ?: return null
        val array = json.opt("questions") as? JSONArray ?: return null
        if (array.length() == 0) return null
        val questions = (0 until array.length()).map { index ->
            val question = array.opt(index) as? JSONObject ?: return null
            val header = question.opt("header") as? String ?: return null
            val text = question.opt("question") as? String ?: return null
            val rawOptions = question.opt("options") as? JSONArray ?: return null
            val options = (0 until rawOptions.length()).map { at ->
                val option = rawOptions.opt(at) as? JSONObject ?: return null
                QuestionMeta.Option(
                    option.opt("label") as? String ?: return null,
                    option.opt("description") as? String, option.opt("preview") as? String,
                )
            }
            QuestionMeta.Question(
                id = question.opt("id") as? String, header = header, question = text, options = options,
                multiSelect = question.opt("multiSelect") == true,
                allowCustomAnswer = question.opt("allowCustomAnswer") as? Boolean,
                isSecret = question.opt("isSecret") == true,
            )
        }
        return QuestionMeta(questions, json.opt("allowCustomAnswer") == true)
    }

    /** An answered question's answers from its outcome `_meta` (Lody, Claude or Codex shape), as lists. */
    private fun answers(outcome: JSONObject?): Map<String, List<String>> {
        val meta = outcome?.optJSONObject("_meta") ?: return emptyMap()
        val raw = meta.optJSONObject("lody")?.optJSONObject("elicitation")?.optJSONObject("answers")
            ?: meta.optJSONObject("claudeCode")?.optJSONObject("askUserQuestion")?.optJSONObject("answers")
            ?: meta.optJSONObject("codex")?.optJSONObject("requestUserInput")?.optJSONObject("answers")
            ?: return emptyMap()
        fun strings(value: Any?): List<String>? = when (value) {
            is String -> listOf(value)
            is JSONArray -> (0 until value.length()).mapNotNull { value.opt(it) as? String }
            is JSONObject -> strings(value.opt("answers"))
            else -> null
        }
        return raw.keys().asSequence().mapNotNull { key -> strings(raw.opt(key))?.takeIf { it.isNotEmpty() }?.let { key to it } }.toMap()
    }

    private fun attachments(items: List<JSONObject>) = items.flatMap { item ->
        when (item.optString("type")) {
            "image" -> listOfNotNull(item.optJSONObject("image"))
            "image_group" -> item.optJSONArray("images")?.objects().orEmpty()
            else -> emptyList()
        }.map(::imageAttachment) +
            listOfNotNull(item.optJSONObject("file")?.takeIf { item.optString("type") == "file" }?.let {
                val name = it.optString("fileName").ifBlank { "file" }
                MessageAttachment(name, image = false, file = it.optString("id").takeIf { id -> id.isNotEmpty() }?.let { id ->
                    app.lody.android.chat.SessionFileRef(
                        id, name,
                        storageSessionId = (it.opt("storageSessionId") as? String)?.takeIf { value -> value.isNotBlank() },
                        transport = (it.opt("transport") as? String)?.takeIf { value -> value.isNotBlank() },
                        sizeBytes = (it.opt("sizeBytes") as? Number)?.toLong()?.takeIf { size -> size >= 0 },
                        mimeType = (it.opt("mimeType") as? String)?.takeIf { value -> value.isNotBlank() },
                        encryption = app.lody.android.e2ee.E2eeAttachmentManifest.fromJson(it.optJSONObject("encryption")),
                    )
                })
            })
    }

    /** A user attachment picture; its session image is kept when the server gave it an id. */
    private fun imageAttachment(image: JSONObject): MessageAttachment =
        MessageAttachment(image.optString("fileName").ifBlank { "image" }, image = true, turnImage(image))

    /** One projected `image` block: addressable only with a non-blank id; sizes must be positive. */
    private fun turnImage(image: JSONObject): TurnImage? {
        val id = image.optString("id").ifBlank { return null }
        fun size(key: String) = (image.opt(key) as? Number)?.toInt()?.takeIf { it > 0 }
        return TurnImage(
            id, image.optString("fileName").ifBlank { "image" },
            (image.opt("storageSessionId") as? String)?.takeIf { it.isNotBlank() }, size("width"), size("height"),
            encryption = app.lody.android.e2ee.E2eeAttachmentManifest.fromJson(image.optJSONObject("encryption")),
        )
    }
    private fun JSONObject.text(key: String) = get(key) as String
    fun JSONObject.nonnegative(key: String): Long {
        val value = get(key)
        require(value is Int || value is Long)
        return (value as Number).toLong().also { require(it >= 0) }
    }
    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
    private fun strings(array: JSONArray) = (0 until array.length()).map { array.get(it) as String }

    private fun parseMessageAuthor(raw: JSONObject): MessageAuthor? {
        if (raw.optString("kind") != "agent") return null
        val sessionId = (raw.opt("sessionId") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val turnId = (raw.opt("turnId") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val name = (raw.opt("name") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val role = raw.optJSONObject("role")?.let { r ->
            val roleId = (r.opt("id") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return@let null
            val roleName = (r.opt("name") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return@let null
            val revision = (r.opt("revision") as? Number)?.toInt()?.takeIf { it >= 0 } ?: return@let null
            val emoji = (r.opt("emoji") as? String).orEmpty()
            MessageAuthorRole(id = roleId, revision = revision, name = roleName, emoji = emoji)
        }
        val model = raw.optJSONObject("model")?.let { m ->
            val modelId = (m.opt("id") as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: return@let null
            val source = (m.opt("source") as? String)?.takeIf { it == "runtime" || it == "configured" } ?: return@let null
            val modelName = (m.opt("name") as? String)?.trim()?.takeIf { it.isNotEmpty() }
            val displayName = (m.opt("displayName") as? String)?.trim()?.takeIf { it.isNotEmpty() }
                ?: modelName?.takeIf { it != modelId }
                ?: modelId
            MessageAuthorModel(id = modelId, name = modelName, displayName = displayName, source = source)
        }
        return MessageAuthor(
            sessionId = sessionId,
            turnId = turnId,
            agentConfigId = (raw.opt("agentConfigId") as? String)?.trim()?.takeIf { it.isNotEmpty() },
            cliType = (raw.opt("cliType") as? String)?.trim()?.takeIf { it.isNotEmpty() },
            agentType = (raw.opt("agentType") as? String)?.trim()?.takeIf { it.isNotEmpty() },
            brandId = (raw.opt("brandId") as? String)?.trim()?.takeIf { it.isNotEmpty() },
            name = name,
            role = role,
            model = model,
            reasoningEffort = (raw.opt("reasoningEffort") as? String)?.trim()?.takeIf { it.isNotEmpty() },
            fastMode = raw.opt("fastMode") as? Boolean,
            planMode = raw.opt("planMode") as? Boolean,
        )
    }

    /** Decodes upstream `forkSession` responses into the closed [ForkSessionResult] domain type. */
    fun forkSession(json: JSONObject?): ForkSessionResult = when (json?.optString("state")) {
        "ready" -> ForkSessionResult.Ready(worktreeAvailable = json.optBoolean("worktreeAvailable", false))
        "created" -> ForkSessionResult.Created
        "confirmation_required" -> {
            val reason = ForkConfirmationReason.fromWire(json.optString("reason").takeIf { it.isNotEmpty() })
            if (reason != null) ForkSessionResult.ConfirmationRequired(reason) else ForkSessionResult.Unknown
        }
        "rejected" -> ForkSessionResult.Rejected(ForkRejectReason.fromWire(json.optString("reason").takeIf { it.isNotEmpty() }))
        else -> ForkSessionResult.Unknown
    }

    internal fun parseMachinePresence(raw: String): MachinePresenceInfo {
        if (raw.isBlank()) return MachinePresenceInfo()
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return MachinePresenceInfo()
        val live = json.optString("state") == "live"
        val online = if (live) {
            val arr = json.optJSONArray("onlineMachineIds")
            if (arr != null) (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }.toSet() else emptySet()
        } else {
            emptySet()
        }
        val resources = buildMap {
            if (!live) return@buildMap
            val map = json.optJSONObject("machineResources") ?: return@buildMap
            for (machineId in map.keys()) {
                val entry = map.optJSONObject(machineId) ?: continue
                val cp = entry.opt("cp").toNonNegativeInt() ?: continue
                val cc = entry.opt("cc").toPositiveInt() ?: continue
                val mu = entry.opt("mu").toNonNegativeInt() ?: continue
                val mt = entry.opt("mt").toPositiveInt() ?: continue
                val rawDf = entry.opt("df").takeUnless { it == null || it == JSONObject.NULL }
                val rawDt = entry.opt("dt").takeUnless { it == null || it == JSONObject.NULL }
                if ((rawDf == null) != (rawDt == null)) continue
                val df = rawDf?.toNonNegativeInt()
                val dt = rawDt?.toPositiveInt()
                if (rawDf != null && (df == null || dt == null)) continue
                put(machineId, MachineResources(cp = cp, cc = cc, mu = mu, mt = mt, df = df, dt = dt))
            }
        }
        return MachinePresenceInfo(live = live, onlineMachineIds = online, machineResources = resources)
    }

    private fun Any?.toNonNegativeInt(): Int? {
        val number = this as? Number ?: return null
        val doubleValue = number.toDouble()
        if (!doubleValue.isFinite() || doubleValue < 0.0 || doubleValue % 1.0 != 0.0) return null
        return doubleValue.toInt()
    }

    private fun Any?.toPositiveInt(): Int? = toNonNegativeInt()?.takeIf { it >= 1 }

    private const val MAX_TOOL_IMAGE_BASE64_CHARS = 20 * 1024 * 1024
    private const val MAX_TOOL_IMAGE_BYTES = 15 * 1024 * 1024
    private val SAFE_TOOL_IMAGE_MIME_TYPES = setOf("image/png", "image/jpeg", "image/gif", "image/webp")

    internal fun decodeToolImage(mimeType: String?, data: String?, uri: String?): StepBlock.Image? {
        val rawMime: String
        val rawBase64: String
        if (!data.isNullOrBlank()) {
            rawMime = mimeType ?: return null
            rawBase64 = data
        } else if (!uri.isNullOrBlank() && uri.startsWith("data:", ignoreCase = true)) {
            val comma = uri.indexOf(',')
            if (comma == -1) return null
            val header = uri.substring(5, comma)
            val parts = header.split(';').map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.lastOrNull()?.equals("base64", ignoreCase = true) != true) return null
            rawMime = parts.firstOrNull() ?: return null
            rawBase64 = uri.substring(comma + 1)
        } else {
            return null
        }
        val normalized = rawMime.substringBefore(';').trim().lowercase().let {
            if (it == "image/jpg") "image/jpeg" else it
        }
        if (normalized !in SAFE_TOOL_IMAGE_MIME_TYPES) return null
        val cleaned = rawBase64.filterNot { it.isWhitespace() }
        if (cleaned.isEmpty() || cleaned.length > MAX_TOOL_IMAGE_BASE64_CHARS) return null
        val bytes = runCatching { java.util.Base64.getDecoder().decode(cleaned) }.getOrNull() ?: return null
        if (bytes.isEmpty() || bytes.size > MAX_TOOL_IMAGE_BYTES) return null
        val extension = app.lody.android.chat.imageExtensionForMime(normalized)
        return StepBlock.Image(mimeType = normalized, bytes = bytes, fileName = "image.$extension")
    }
}

internal fun JSONObject.withQueueSource(source: QueueSource?, includeId: Boolean = false): JSONObject = apply {
    source ?: return@apply
    if (includeId) put("queueSourceId", source.id)
    put("queueSourceCid", source.cid)
    put("queueSourceRevision", source.revision)
    put("queueOperationId", source.operationId)
}

internal fun RuntimeCommand.RetryPendingInput.options(): JSONObject = JSONObject().apply {
    put("ownedRequest", ownedRequest)
    put("ownedRevision", ownedRevision)
    put("steerTarget", steerTarget)
    if (readOnly) put("readOnly", true)
    if (repairDispatch && !readOnly && !steerTarget.isNullOrBlank()) put("repairDispatch", true)
    if (background) put("background", true)
    withQueueSource(source, includeId = true)
}

internal fun JSONObject.sendResult(state: String, reason: String?): RuntimeResult.Sent =
    RuntimeResult.Sent(
        state, reason, opt("rpcAccepted") as? Boolean,
        opt("ownedRequest") as? String,
        opt(if (state == "prepared") "ownedRevision" else "revisionId") as? String,
        optBoolean("awaitingGuide"),
    )
