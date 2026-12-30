package app.lody.android.chat

import app.lody.android.BuildConfig
import app.lody.android.create.observeAgentRoles
import app.lody.android.create.observeMcpCatalog
import app.lody.android.diagnostics.Diagnostics
import app.lody.android.diagnostics.DiagnosticsStore
import app.lody.android.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*

internal val ChatDisconnectedStatuses = setOf("offline", "failed", "stopped")

private data class ObserveLease(
    val scope: RuntimeScope?,
    val generation: Long,
    val phase: RuntimePhase,
    val active: Boolean,
)

/** Merge (`method`) or mark ready (`method` null) one PR with the scope's verified account. */
fun interface PullRequestWriter {
    suspend fun write(scope: RuntimeScope, repository: String, number: Int, method: String?)
}

/** GitHub's merge state for one PR with the scope's verified account; null while GitHub computes it. */
fun interface PullRequestMergeReader {
    suspend fun read(scope: RuntimeScope, repository: String, number: Int): String?
}

/** Independent reads so a transient failure can retry just the affected section. */
interface PullRequestDetailsReader {
    suspend fun comments(scope: RuntimeScope, repository: String, number: Int): List<PullRequestComment>
    suspend fun read(scope: RuntimeScope, repository: String, number: Int): PullRequestDetails
}

/** A merged PR's own head branch, with the scope's verified account: probed (a read) and deleted (a write, never retried). */
interface PullRequestBranches {
    /** Null when it does not apply (not merged, a fork's head) or GitHub gave no answer. */
    suspend fun exists(scope: RuntimeScope, repository: String, number: Int): Boolean?
    suspend fun delete(scope: RuntimeScope, repository: String, number: Int)
}

private object UnavailableBranches : PullRequestBranches {
    override suspend fun exists(scope: RuntimeScope, repository: String, number: Int): Boolean? = null
    override suspend fun delete(scope: RuntimeScope, repository: String, number: Int) = throw GitHubWriteFailure("unavailable")
}

/** Debug builds leave one line naming the failed diff read; release stays silent. */
private fun logDiffFailure(sessionId: String, path: String?, reason: String?, error: Throwable? = null) {
    if (BuildConfig.DEBUG) android.util.Log.w("LodyDiff", diffFailureLog(sessionId, path, reason, error))
}

/** A screen subscription uses the app's existing workspace lease; it never creates a runtime. */
class ChatRepository(
    private val owner: RuntimeOwner,
    private val pullRequests: PullRequestWriter = PullRequestWriter { _, _, _, _ -> throw GitHubWriteFailure("unavailable") },
    private val attachments: AttachmentUploader = AttachmentUploader { _, _, _ -> throw AttachmentFailure("unavailable") },
    private val mergeStates: PullRequestMergeReader = PullRequestMergeReader { _, _, _ -> throw GitHubWriteFailure("unavailable") },
    private val branches: PullRequestBranches = UnavailableBranches,
    private val details: PullRequestDetailsReader = object : PullRequestDetailsReader {
        override suspend fun read(scope: RuntimeScope, repository: String, number: Int): PullRequestDetails = throw GitHubWriteFailure("unavailable")
        override suspend fun comments(scope: RuntimeScope, repository: String, number: Int): List<PullRequestComment> = throw GitHubWriteFailure("unavailable")
    },
    private val recoverConnection: () -> Unit = {},
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private val previewCacheLock = Any()
    private val previewCache = object : LinkedHashMap<Pair<RuntimeScope, String>, SessionSnapshot>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<RuntimeScope, String>, SessionSnapshot>?): Boolean =
            size > MAX_PREVIEW_CACHE
    }

    internal fun recordPreview(scope: RuntimeScope, snapshot: SessionSnapshot) {
        if (snapshot.overflow || (!snapshot.readable && snapshot.messages.isEmpty())) return
        synchronized(previewCacheLock) {
            previewCache.entries.removeIf { it.key.first != scope }
            previewCache[scope to snapshot.id] = snapshot
        }
    }

    private fun cachedPreview(scope: RuntimeScope, id: String): SessionSnapshot? = synchronized(previewCacheLock) {
        previewCache[scope to id]
    }

    /**
     * Non-disruptively loads a conversation's latest window for a Home context-menu tail preview
     * without replacing the foreground watched session or sending read receipts.
     */
    fun peek(scope: RuntimeScope, id: String): Flow<SessionSnapshot?> = channelFlow {
        cachedPreview(scope, id)?.let { send(it) }
        val events = launch(start = CoroutineStart.UNDISPATCHED) {
            owner.events.collect { emission ->
                val snapshot = when (val event = emission.event) {
                    is RuntimeEvent.SessionUpdated -> event.snapshot
                    is RuntimeEvent.SessionCached -> event.snapshot
                    else -> return@collect
                }
                if (emission.scope == scope && emission.generation == owner.state.value.status.generation && snapshot.id == id) {
                    recordPreview(scope, snapshot)
                    send(snapshot)
                }
            }
        }
        var reserved = false
        try {
            try {
                owner.use(scope) { it.execute(RuntimeCommand.EnsureSession(id)) }
                reserved = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val faultCode = (error as? RuntimeException)?.fault?.code
                val limit = faultCode == "session_limit" || faultCode == "runtime_command_failed:session_limit"
                // Fall back to any cached snapshot or empty state when offline/unavailable.
                if (cachedPreview(scope, id) == null) {
                    send(SessionSnapshot(id, "offline", emptyList(), sendReady = false, controlReady = false, overflow = limit))
                }
            }
            awaitCancellation()
        } finally {
            events.cancel()
            if (reserved) {
                withContext(NonCancellable) {
                    try { owner.use(scope) { it.execute(RuntimeCommand.ReleaseReserve(id)) } }
                    catch (_: Exception) { /* Replaced/suspended runtime already cleared reserves. */ }
                }
            }
        }
    }.conflate()
    /** Uploads a turn's attachments natively; only the returned references reach the runtime. */
    suspend fun upload(scope: RuntimeScope, sessionId: String, items: List<PendingAttachment>): List<org.json.JSONObject> =
        if (items.isEmpty()) emptyList() else attachments.upload(scope, sessionId, items)

    suspend fun messageAction(scope: RuntimeScope, kind: String, payload: org.json.JSONObject): org.json.JSONObject =
        owner.use(scope) { (it.execute(RuntimeCommand.MessageAction(kind, payload)) as RuntimeResult.MessageAction).value }

    /** Reads fork eligibility (`targetSessionId == null`) or forks once into `targetSessionId`. */
    suspend fun forkSession(
        scope: RuntimeScope,
        sourceSessionId: String,
        sourceTurnId: String,
        targetSessionId: String? = null,
        destination: ForkDestination = ForkDestination.Shared,
        acknowledgeDirtySource: Boolean = false,
    ): ForkSessionResult =
        owner.use(scope) {
            (it.execute(
                RuntimeCommand.ForkSession(
                    sourceSessionId = sourceSessionId,
                    sourceTurnId = sourceTurnId,
                    targetSessionId = targetSessionId,
                    destination = destination,
                    acknowledgeDirtySource = acknowledgeDirtySource,
                )
            ) as RuntimeResult.ForkSession).value
        }

    /** Archives or unarchives a conversation; a write, never retried. */
    suspend fun setArchived(scope: RuntimeScope, id: String, archived: Boolean) {
        owner.use(scope) { it.execute(RuntimeCommand.ArchiveSession(id, archived)) }
    }

    /** Renames a conversation; a write, never retried. */
    suspend fun rename(scope: RuntimeScope, id: String, title: String) {
        owner.use(scope) { it.execute(RuntimeCommand.RenameSession(id, title)) }
    }

    /** Generates a draft title from recent conversation history without writing SessionMeta. */
    suspend fun generateSessionTitle(scope: RuntimeScope, id: String): GeneratedSessionTitleResult =
        owner.use(scope) { (it.execute(RuntimeCommand.GenerateSessionTitle(id)) as RuntimeResult.GeneratedTitle).value }

    /** Changes the conversation owner; a write, never retried. */
    suspend fun setOwner(scope: RuntimeScope, id: String, userId: String) {
        owner.use(scope) { it.execute(RuntimeCommand.SetSessionOwner(id, userId)) }
    }

    /** Deletes a conversation and its contained Tabs; a write, never retried. */
    suspend fun delete(scope: RuntimeScope, id: String, ids: List<String>): List<String> =
        owner.use(scope) { (it.execute(RuntimeCommand.DeleteSession(id, ids)) as RuntimeResult.Deleted).ids }

    /** The conversation's working directory on its computer; a read, safe to retry. */
    suspend fun workspacePath(scope: RuntimeScope, id: String): String? =
        owner.use(scope) { (it.execute(RuntimeCommand.SessionWorkspacePath(id)) as RuntimeResult.WorkspacePath).path }

    /** The transcript as Markdown; a read, safe to retry. */
    suspend fun conversationMarkdown(
        scope: RuntimeScope,
        id: String,
        participants: Map<String, String>,
        incompleteNotice: String,
        throughMessageId: String? = null,
    ): ConversationMarkdownResult =
        owner.use(scope) {
            (it.execute(RuntimeCommand.ConversationMarkdown(id, participants, incompleteNotice, throughMessageId)) as RuntimeResult.ConversationMarkdown).value
        }

    /** One Status view / pin-section change, planned and written by the runtime; never retried. */
    suspend fun statusView(scope: RuntimeScope, command: StatusViewCommand, list: StatusViewScope?): Int =
        owner.use(scope) { (it.execute(RuntimeCommand.StatusView(command, list)) as RuntimeResult.StatusViewWrites).writes }

    /** The Later presets on the runtime's synced clock; a read. */
    suspend fun snoozePresets(scope: RuntimeScope): List<SnoozePreset> =
        owner.use(scope) { (it.execute(RuntimeCommand.SnoozePresets) as RuntimeResult.SnoozePresets).value }

    /** Read receipt up to [lastReadAt] and/or seen-failure acknowledgement [seenFailedUserMsgId]. */
    suspend fun markRead(
        scope: RuntimeScope,
        id: String,
        lastReadAt: Long? = null,
        seenFailedUserMsgId: String? = null,
    ) {
        owner.use(scope) { it.execute(RuntimeCommand.MarkRead(id, lastReadAt, seenFailedUserMsgId)) }
    }

    /** Marks a conversation unread by moving its read cursor behind the latest message. */
    suspend fun markUnread(scope: RuntimeScope, id: String) {
        owner.use(scope) { it.execute(RuntimeCommand.MarkUnread(id)) }
    }

    suspend fun unlinkPullRequest(scope: RuntimeScope, id: String, url: String) {
        owner.use(scope) { it.execute(RuntimeCommand.UnlinkPullRequest(id, url)) }
    }

    suspend fun setTabClosed(scope: RuntimeScope, id: String, closed: Boolean) {
        owner.use(scope) { it.execute(RuntimeCommand.SetTabClosed(id, closed)) }
    }

    suspend fun setCollaborationStopped(scope: RuntimeScope, id: String, stopped: Boolean) {
        owner.use(scope) { it.execute(RuntimeCommand.SetCollaborationStopped(id, stopped)) }
    }

    suspend fun createTab(scope: RuntimeScope, parentId: String, id: String, title: String): CreationReceipt =
        owner.use(scope) { (it.execute(RuntimeCommand.CreateTab(parentId, id, title)) as RuntimeResult.Created).value }

    /** One step's detail from the watched session's replica; a read, safe to retry. */
    suspend fun detail(scope: RuntimeScope, sessionId: String, entryId: String, itemId: String): StepDetail =
        owner.use(scope) { (it.execute(RuntimeCommand.ItemDetail(sessionId, entryId, itemId)) as RuntimeResult.Detail).value }

    /** A changed file's diff for one turn, read from the session's computer; safe to retry. */
    suspend fun turnDiff(
        scope: RuntimeScope,
        sessionId: String,
        entryId: String,
        path: String,
        cursor: String? = null,
    ): FileDiff = try {
        val value = owner.use(scope) {
            (it.execute(RuntimeCommand.TurnDiff(sessionId, entryId, path, cursor)) as RuntimeResult.Diff).value
        }
        value.unavailable?.let { logDiffFailure(sessionId, path, it) }
        value
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (error: Exception) { logDiffFailure(sessionId, path, null, error); throw error }

    /** Every file the working tree changed, read from the session's computer; safe to retry. */
    suspend fun workspaceChanges(
        scope: RuntimeScope,
        sessionId: String,
        diffScope: DiffScope,
        cursor: String? = null,
        limit: Int? = null,
    ): WorkspaceChanges = try {
        val value = owner.use(scope) {
            (it.execute(RuntimeCommand.WorkspaceChanges(sessionId, diffScope, cursor, limit)) as RuntimeResult.WorkspaceChanges).value
        }
        if (value is WorkspaceChanges.Unavailable) logDiffFailure(sessionId, null, value.reason)
        value
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (error: Exception) { logDiffFailure(sessionId, null, null, error); throw error }

    /** One changed file's current diff against its base, read from the session's computer; safe to retry. */
    suspend fun fileDiff(
        scope: RuntimeScope,
        sessionId: String,
        path: String,
        diffScope: DiffScope,
        cursor: String? = null,
    ): FileDiff = try {
        val value = owner.use(scope) {
            (it.execute(RuntimeCommand.FileDiff(sessionId, path, diffScope, cursor)) as RuntimeResult.Diff).value
        }
        value.unavailable?.let { logDiffFailure(sessionId, path, it) }
        value
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (error: Exception) { logDiffFailure(sessionId, path, null, error); throw error }

    /** One folder of the session's local project ("" is the project root); a read, safe to retry. */
    suspend fun listDir(
        scope: RuntimeScope,
        sessionId: String,
        relativePath: String,
        cursor: String? = null,
        limit: Int? = null,
    ): DirectoryListing =
        owner.use(scope) {
            (it.execute(RuntimeCommand.ListDir(sessionId, relativePath, cursor, limit)) as RuntimeResult.Directory).value
        }

    /** One file's contents from the session's computer; a read, safe to retry. */
    suspend fun readFile(scope: RuntimeScope, sessionId: String, path: String): FileContent =
        owner.use(scope) { (it.execute(RuntimeCommand.ReadFile(sessionId, path)) as RuntimeResult.File).value }

    /**
     * Reads one computer file with automatic `readFileChunk` fallback up to [maxBytes] (default
     * 5 MiB) when single-shot `readFile` returns `too_large` (e.g. > 64 KiB over Code Collab v3).
     */
    suspend fun readFileContent(
        scope: RuntimeScope,
        sessionId: String,
        path: String,
        maxBytes: Long = ProjectFiles.MAX_INLINE_CHUNKED_READ_BYTES,
    ): FileContent = readComputerFileContent(
        path = path,
        readFile = { target -> readFile(scope, sessionId, target) },
        readFileChunk = { target, offset, revision -> readFileChunk(scope, sessionId, target, offset, revision) },
        maxBytes = maxBytes,
    )

    /** One 512 KiB range of a computer file (paid workspaces up to 100 MiB); a read, safe to retry. */
    suspend fun readFileChunk(
        scope: RuntimeScope,
        sessionId: String,
        path: String,
        offset: Long,
        revision: String? = null,
    ): FileChunk =
        owner.use(scope) {
            (it.execute(RuntimeCommand.ReadFileChunk(sessionId, path, offset, revision)) as RuntimeResult.FileChunkResult).value
        }

    /** Persisted shareable turns and caption provenance from the watched session; a read, safe to retry. */
    suspend fun shareMessages(scope: RuntimeScope, sessionId: String): ConversationShareData =
        owner.use(scope) { (it.execute(RuntimeCommand.ConversationShareMessages(sessionId)) as RuntimeResult.ConversationShare).value }

    suspend fun retryPendingInput(scope: RuntimeScope, sessionId: String, inputId: String): String =
        owner.use(scope) { (it.execute(RuntimeCommand.RetryPendingInput(sessionId, inputId)) as RuntimeResult.PendingInputRetried).state }

    suspend fun inspectInput(scope: RuntimeScope, request: RuntimeCommand.RetryPendingInput): RuntimeResult.PendingInputRetried =
        owner.use(scope) { it.execute(request) as RuntimeResult.PendingInputRetried }

    suspend fun forgetPendingInput(scope: RuntimeScope, sessionId: String, inputId: String) {
        owner.use(scope) { it.execute(RuntimeCommand.ForgetPendingInput(sessionId, inputId)) }
    }

    suspend fun loadOlder(scope: RuntimeScope, sessionId: String) {
        owner.use(scope) { it.execute(RuntimeCommand.LoadOlderSession(sessionId)) }
    }

    /** A direct GitHub write from the action bar; never retried (see [GitHubPullRequestWrites]). */
    suspend fun mergePullRequest(scope: RuntimeScope, repository: String, number: Int, method: String) =
        pullRequests.write(scope, repository, number, method)

    suspend fun markReady(scope: RuntimeScope, repository: String, number: Int) =
        pullRequests.write(scope, repository, number, null)

    /** A read, safe to repeat: whether a merged PR's head branch still exists (the PR panel's Delete branch). */
    suspend fun headBranchExists(scope: RuntimeScope, repository: String, number: Int): Boolean? =
        branches.exists(scope, repository, number)

    /** A direct GitHub write from the PR panel; never retried. */
    suspend fun deleteBranch(scope: RuntimeScope, repository: String, number: Int) =
        branches.delete(scope, repository, number)

    /** A read, safe to repeat: the description and state for any PR panel. */
    suspend fun pullRequestDetails(scope: RuntimeScope, repository: String, number: Int): PullRequestDetails =
        details.read(scope, repository, number)

    suspend fun pullRequestComments(scope: RuntimeScope, repository: String, number: Int): List<PullRequestComment> =
        details.comments(scope, repository, number)

    /** A read, safe to repeat: used to settle the merge state after Ready for review. */
    suspend fun mergeState(scope: RuntimeScope, repository: String, number: Int): String? =
        mergeStates.read(scope, repository, number)

    /** The billing refusal a turn would meet (`workspace_payment_required`), or null when admitted. A read. */
    suspend fun turnQuota(scope: RuntimeScope, sessionId: String): String? =
        owner.use(scope) { (it.execute(RuntimeCommand.TurnQuota(sessionId)) as RuntimeResult.Sent).takeIf { sent -> sent.state == "not_sent" }?.reason }

    /** The workspace's plan tier for the free-turn notice; null when unknown. A read, safe to repeat. */
    suspend fun planTier(scope: RuntimeScope): String? =
        owner.use(scope) { (it.execute(RuntimeCommand.WorkspacePlan) as? RuntimeResult.Plan)?.tier }

    /** The project's provider choices (models, efforts, modes) for the composer's run config; a read. */
    suspend fun options(scope: RuntimeScope, projectId: String?): CreationOptions =
        owner.use(scope) { (it.execute(RuntimeCommand.GetCreationOptions(projectId)) as RuntimeResult.Options).value }

    /** Agent Roles readable by this user, for the conversation's Role row; a read. */
    suspend fun roles(scope: RuntimeScope): List<AgentRole> =
        owner.use(scope) { (it.execute(RuntimeCommand.ListAgentRoles) as RuntimeResult.Roles).value }

    /** Re-reads readable Agent Roles when the runtime becomes ready or Roles/options change. */
    fun observeRoles(scope: RuntimeScope): Flow<List<AgentRole>?> = owner.observeAgentRoles(scope)

    /** Workspace MCP servers and per-project defaults; a read. */
    suspend fun mcpCatalog(scope: RuntimeScope): McpCatalog =
        owner.use(scope) { (it.execute(RuntimeCommand.ListMcpCatalog) as RuntimeResult.McpCatalog).value }

    /** Re-reads the workspace MCP catalog when the runtime becomes ready or MCP settings change. */
    fun observeMcpCatalog(scope: RuntimeScope): Flow<McpCatalog?> = owner.observeMcpCatalog(scope)

    /** One mention category for the composer's @ panel; a read, safe to retry. */
    suspend fun mentions(scope: RuntimeScope, category: String, session: CatalogSession?): MentionCatalogPage =
        owner.use(scope) {
            val source = MentionSource(sessionId = session?.id, cliType = session?.cliType, agentType = session?.agentType)
            (it.execute(RuntimeCommand.MentionCatalog(category, source)) as RuntimeResult.Mentions).value
        }

    /** A prompt shortcut's body ({prompt, mentions}); a read. */
    suspend fun shortcut(scope: RuntimeScope, id: String): org.json.JSONObject =
        owner.use(scope) { (it.execute(RuntimeCommand.ShortcutBody(id)) as RuntimeResult.Shortcut).value }

    /** The watched session's managed web preview: create (or reuse), check status, or revoke. Never retried. */
    suspend fun browserPreview(
        scope: RuntimeScope,
        sessionId: String,
        action: BrowserPreviewAction = BrowserPreviewAction.CREATE,
        restart: Boolean = false,
        stopProcess: Boolean = false,
    ): BrowserPreviewReply =
        owner.use(scope) { (it.execute(RuntimeCommand.SessionPreview(sessionId, action, restart, stopProcess)) as RuntimeResult.Preview).value }

    /** One iOS Simulator / Android Emulator lifecycle call for the session; start and stop are never retried. */
    suspend fun deviceControl(scope: RuntimeScope, platform: DevicePlatform, sessionId: String, command: DeviceCommand): DeviceControlReply =
        owner.use(scope) { (it.execute(RuntimeCommand.DeviceControl(platform, sessionId, command)) as RuntimeResult.Device).value }

    /** Remote automation read or mutation for a plaintext session (list / settings / configure / cancel). */
    suspend fun sessionAutomation(
        scope: RuntimeScope,
        sessionId: String,
        command: SessionAutomationCommand,
    ): SessionAutomationReply =
        owner.use(scope) { (it.execute(RuntimeCommand.SessionAutomation(sessionId, command)) as RuntimeResult.Automation).value }

    /** Stops the running turn; never retried (a lost reply is reported, not replayed). */
    suspend fun stop(scope: RuntimeScope, sessionId: String, machineId: String, turnId: String) {
        owner.use(scope) { it.execute(RuntimeCommand.StopTurn(sessionId, machineId, turnId)) }
    }

    /** Steers the running turn with a queued item; never retried. */
    suspend fun steer(
        scope: RuntimeScope,
        sessionId: String,
        machineId: String,
        turnId: String,
        messageId: String,
        interrupt: Boolean = false,
        source: app.lody.android.runtime.QueueSource? = null,
    ): RuntimeResult.TurnControlled = owner.use(scope) {
        it.execute(RuntimeCommand.SteerTurn(sessionId, machineId, turnId, messageId, interrupt, source)) as RuntimeResult.TurnControlled
    }

    /** Mutates the watched session's message queue (remove, reorder, lock, unlock, save, send). */
    suspend fun manageQueue(scope: RuntimeScope, payload: org.json.JSONObject): RuntimeResult.QueueManaged = owner.use(scope) {
        it.execute(RuntimeCommand.ManageMessageQueue(payload)) as RuntimeResult.QueueManaged
    }

    /** Saves / creates or dismisses an Agent's proposal; a write, never retried (failures throw their code). */
    suspend fun decideProposal(scope: RuntimeScope, sessionId: String, entryId: String, itemId: String, accept: Boolean) {
        owner.use(scope) { it.execute(RuntimeCommand.DecideProposal(sessionId, entryId, itemId, accept)) }
    }

    /** Reads an edit proposal's live schedule (failures throw their code). */
    suspend fun inspectProposal(scope: RuntimeScope, sessionId: String, entryId: String, itemId: String): ProposalInspection =
        owner.use(scope) { (it.execute(RuntimeCommand.InspectProposal(sessionId, entryId, itemId)) as RuntimeResult.ProposalInspected).value }

    /**
     * Answers a permission request (a tool permission, a plan approval, or an ask-user-question with
     * its [answers]) with one of its options: `accepted`, `stale` or `conflict`. A write, never
     * retried (failures throw their code).
     */
    suspend fun respondPermission(
        scope: RuntimeScope, sessionId: String, entryId: String, itemId: String, requestId: String, optionId: String,
        answers: Map<String, Any>? = null,
    ): String = owner.use(scope) {
        (it.execute(RuntimeCommand.RespondPermission(sessionId, entryId, itemId, requestId, optionId, answers)) as RuntimeResult.PermissionAnswered).state
    }

    /** Sends one text turn on the scope's lease. Never retried: an uncertain write is `unknown`. */
    suspend fun send(scope: RuntimeScope, request: SendTextRequest): RuntimeResult.Sent =
        owner.use(scope) { it.execute(RuntimeCommand.SendText(request)) as RuntimeResult.Sent }

    /**
     * Observes one conversation over the app's workspace lease and owns all foreground reconnection:
     * lease recovery via [recoverConnection], `WatchSession` startup/backoff retries, and in-place
     * re-watch when JS emits a disconnected status while `READY` (preserving the observer,
     * `QuickJsMarkdownRepair`, and transcript caches without sending `CloseSession`).
     * Pauses completely while `!RuntimeOwner.state.active` or `SUSPENDED`, and resets backoff on
     * foreground return or `"live"` sync.
     */
    fun observe(
        scope: RuntimeScope,
        id: String,
        historyStart: () -> Int? = { null },
        historyAnchorId: () -> String? = { null },
        autoReconnect: Boolean = true,
    ): Flow<SessionSnapshot> = channelFlow {
        var latest = SessionSnapshot(id, "syncing", emptyList())
        // Persists across lease phase transitions (e.g. FAILED -> STARTING -> FAILED) so backoff
        // escalates properly and only resets on `"live"` or foreground return (`active: false -> true`).
        var reconnectAttempt = 0
        var immediateReconnectOnForeground = false
        var wasActive = owner.state.value.active
        val rewatchRequests = Channel<Unit>(Channel.CONFLATED)
        val sessionHash = DiagnosticsStore.correlation(id)
        var lastRecordedStatus: String? = null

        fun recordStatusChange(nextStatus: String) {
            if (lastRecordedStatus == nextStatus) return
            lastRecordedStatus = nextStatus
            Diagnostics.record(
                category = "session-sync",
                event = "watch_status",
                fields = mapOf(
                    "session" to sessionHash,
                    "syncStatus" to nextStatus,
                    "attempts" to reconnectAttempt.toString(),
                ),
            )
        }

        suspend fun status(value: String) {
            latest = latest.copy(status = value, sendReady = false, controlReady = false, historySync = null)
            recordStatusChange(value)
            send(latest)
        }

        suspend fun stopWithOverflow() {
            latest = latest.copy(status = "offline", overflow = true, sendReady = false, controlReady = false, historySync = null)
            recordStatusChange("offline")
            send(latest)
        }

        suspend fun watchWithBackoff() {
            var startupRetries = 0
            while (currentCoroutineContext().isActive) {
                try {
                    status("syncing")
                    owner.use(scope) { it.execute(RuntimeCommand.WatchSession(id, historyStart(), historyAnchorId())) }
                    return
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val faultCode = (error as? RuntimeException)?.fault?.code
                    if (faultCode == "session_limit" || faultCode == "runtime_command_failed:session_limit") {
                        stopWithOverflow()
                        return
                    }
                    val transientStartup = faultCode in setOf(
                        "runtime_not_ready",
                        "runtime_command_failed:not_connected",
                    )
                    if (!transientStartup || startupRetries >= 10) {
                        Diagnostics.record(
                            category = "session-sync",
                            event = "watch_retry",
                            fields = buildMap {
                                put("session", sessionHash)
                                put("attempts", reconnectAttempt.toString())
                                DiagnosticsStore.normalizeCode(faultCode ?: "watch_failed")?.let { put("syncCode", it) }
                                DiagnosticsStore.errorName(error.javaClass.simpleName)?.let { put("errorName", it) }
                            },
                        )
                    }
                    if (transientStartup && startupRetries < 10) {
                        startupRetries++
                        sleep(200)
                    } else if (!autoReconnect) {
                        status("offline")
                        return
                    } else {
                        status("syncing")
                        val wait = ReadBackoffPolicy.Connection.delayMs(reconnectAttempt) ?: 30_000L
                        sleep(wait)
                        reconnectAttempt++
                    }
                }
            }
        }

        val events = launch(start = CoroutineStart.UNDISPATCHED) {
            owner.events.collect { emission ->
                val event = emission.event as? RuntimeEvent.SessionUpdated ?: return@collect
                if (emission.scope == scope && emission.generation == owner.state.value.status.generation && event.snapshot.id == id) {
                    latest = event.snapshot
                    recordStatusChange(event.snapshot.status)
                    recordPreview(scope, event.snapshot)
                    if (event.snapshot.status == "live") {
                        reconnectAttempt = 0
                        immediateReconnectOnForeground = false
                    } else if (autoReconnect && !event.snapshot.overflow && event.snapshot.status in ChatDisconnectedStatuses) {
                        rewatchRequests.trySend(Unit)
                    }
                    send(latest)
                }
            }
        }
        try {
            owner.state.map { ObserveLease(it.scope, it.status.generation, it.status.phase, it.active) }
                .distinctUntilChanged()
                .collectLatest { lease ->
                    val returnedToForeground = !wasActive && lease.active
                    wasActive = lease.active
                    if (returnedToForeground) {
                        reconnectAttempt = 0
                        immediateReconnectOnForeground = true
                    }
                    // Background or suspended: emit offline and suspend with zero background retries.
                    if (!lease.active || lease.phase == RuntimePhase.SUSPENDED) {
                        status("offline")
                        return@collectLatest
                    }
                    // Lease starting for this scope: wait in syncing without resetting reconnectAttempt.
                    if (lease.scope == scope && lease.phase == RuntimePhase.STARTING) {
                        status("syncing")
                        return@collectLatest
                    }
                    // Unusable or absent lease while foreground: recover via CatalogRepository with capped backoff.
                    if (lease.scope != scope || lease.phase != RuntimePhase.READY) {
                        status("offline")
                        if (!autoReconnect) return@collectLatest
                        while (currentCoroutineContext().isActive) {
                            if (immediateReconnectOnForeground) {
                                immediateReconnectOnForeground = false
                            } else {
                                val wait = ReadBackoffPolicy.Connection.delayMs(reconnectAttempt) ?: 30_000L
                                sleep(wait)
                                reconnectAttempt++
                            }
                            recoverConnection()
                        }
                        return@collectLatest
                    }
                    // Foreground + READY: watch immediately, then handle in-place re-watch requests without CloseSession.
                    immediateReconnectOnForeground = false
                    while (rewatchRequests.tryReceive().isSuccess) { /* Drain stale tokens from prior generations. */ }
                    watchWithBackoff()
                    if (!autoReconnect) awaitCancellation()
                    for (request in rewatchRequests) {
                        if (latest.overflow || latest.status !in ChatDisconnectedStatuses) continue
                        val wait = ReadBackoffPolicy.Connection.delayMs(reconnectAttempt) ?: 30_000L
                        sleep(wait)
                        if (latest.overflow || latest.status !in ChatDisconnectedStatuses) continue
                        reconnectAttempt++
                        watchWithBackoff()
                    }
                }
        } finally {
            rewatchRequests.close()
            events.cancel()
            withContext(NonCancellable) {
                try { owner.use(scope) { it.execute(RuntimeCommand.CloseSession(id)) } }
                catch (_: Exception) { /* A replaced/suspended runtime already fences this lease. */ }
            }
        }
    }.conflate()

    private companion object {
        private const val MAX_PREVIEW_CACHE = 24
    }
}

val SessionSnapshot.readable: Boolean get() = !overflow && (status == "live" || controlReady)

fun SessionSnapshot.shown(readable: SessionSnapshot?): SessionSnapshot =
    if (this.readable || readable == null || readable.id != id) this
    else readable.copy(status = status, overflow = overflow, sendReady = false, controlReady = false, liveStatus = liveStatus)
