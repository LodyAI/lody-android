package app.lody.android.notifications

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.lody.android.auth.Account
import app.lody.android.auth.AccountContext
import app.lody.android.auth.AuthSnapshot
import app.lody.android.auth.AuthState
import app.lody.android.auth.Credential
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.catalog.CatalogState
import app.lody.android.catalog.ConnectionPhase
import app.lody.android.home.ChatAttention
import app.lody.android.home.ChatListModel
import app.lody.android.runtime.CatalogSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Application-owned coordinator for Android 16 Live Updates (Promoted Ongoing Notifications,
 * gracefully falling back to silent ongoing notifications on Android 15 and below).
 *
 * Mirrors iOS `ConversationActivities`: reconciles live foreground catalog state, accepts
 * background FCM data-only updates, and executes one-tap permission responses.
 */
internal class ConversationLiveActivities(
    private val storage: LiveActivityStorage,
    private val presenter: LiveActivityPresenter,
    private val permissionResponder: LiveActivityPermissionResponder,
    private val isPreferenceEnabled: () -> Boolean,
    private val isDirectPushActive: () -> Boolean,
    private val workspaceModePin: (String) -> WorkspaceContentMode,
    private val readStoredAccountContext: suspend () -> AccountContext?,
    private val readStoredCredential: suspend () -> Credential?,
    private val authState: StateFlow<AuthState>,
    private val authSnapshot: () -> AuthSnapshot?,
    private val catalogState: StateFlow<CatalogState>,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
) : DefaultLifecycleObserver {
    private val mutex = Mutex()
    private var deferredJob: Job? = null
    private var hasDeferredUpdate = false
    private var lastUpdateAtMs: Long? = null
    private var inBackground = false
    private var resumeCatalogRevision: Long? = null
    private var resumedAtMs: Long? = null
    private var sawLoadingAfterResume = false
    private var waitingForPostResumeCatalogSync = false

    fun startObserving() {
        scope.launch {
            combine(authState, catalogState) { auth, catalog -> auth to catalog }
                .distinctUntilChanged()
                .collectLatest {
                    reconcileFromCatalog(flushingForBackground = false)
                }
        }
    }

    override fun onStart(owner: LifecycleOwner) {
        scope.launch {
            mutex.withLock {
                inBackground = false
                val existing = storage.readState()
                val catalog = catalogState.value
                if (existing != null && existing.lifecycle != ConversationActivityPolicy.ActivityLifecycle.DISMISSED) {
                    resumeCatalogRevision = catalog.revision
                    resumedAtMs = now()
                    sawLoadingAfterResume = catalog.phase == ConnectionPhase.CONNECTING || catalog.phase == ConnectionPhase.SYNCING
                    waitingForPostResumeCatalogSync = true
                } else {
                    clearPostResumeSyncWait()
                }
            }
            reconcileFromCatalog(flushingForBackground = false)
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        scope.launch {
            val shouldFlush = mutex.withLock {
                inBackground = true
                val hadDeferred = hasDeferredUpdate
                cancelDeferredFlushLocked()
                hadDeferred
            }
            if (shouldFlush) {
                reconcileFromCatalog(flushingForBackground = true)
            }
        }
    }

    fun onPreferenceChanged(enabled: Boolean) {
        scope.launch {
            if (!enabled) {
                mutex.withLock {
                    cancelDeferredFlushLocked()
                    storage.writeState(null)
                    presenter.cancel()
                }
            } else {
                reconcileFromCatalog(flushingForBackground = false)
            }
        }
    }

    fun onConfirmedProviderChanged(direct: Boolean) {
        storage.writeConfirmedProvider(
            if (direct) SharedPrefsLiveActivityStorage.PROVIDER_SELF_HOSTED
            else SharedPrefsLiveActivityStorage.PROVIDER_ONESIGNAL,
        )
    }

    suspend fun clear() {
        mutex.withLock {
            cancelDeferredFlushLocked()
            clearPostResumeSyncWait()
            lastUpdateAtMs = null
            storage.clear()
            presenter.cancel()
        }
    }

    suspend fun onWorkspaceModeDegraded() {
        mutex.withLock {
            val existing = storage.readState() ?: return
            if (workspaceModePin(existing.workspaceId) == WorkspaceContentMode.E2EE) {
                cancelDeferredFlushLocked()
                storage.writeState(null)
                presenter.cancel()
            }
        }
    }

    suspend fun onSummaryDismissed(activityId: String?) {
        mutex.withLock {
            val existing = storage.readState() ?: return
            if (activityId != null && existing.activityId != activityId) return
            if (existing.lifecycle == ConversationActivityPolicy.ActivityLifecycle.ENDED) {
                storage.writeState(existing.copy(lifecycle = ConversationActivityPolicy.ActivityLifecycle.DISMISSED))
            }
        }
    }

    suspend fun onRemotePush(data: Map<String, String>): Boolean {
        val message = LiveActivityWireParser.parse(data) ?: return false
        return mutex.withLock {
            val nowMs = now()
            if (!isPreferenceEnabled() || !presenter.areNotificationsEnabled()) {
                val existing = storage.readState()
                if (existing != null) {
                    cancelDeferredFlushLocked()
                    storage.writeState(null)
                    presenter.cancel()
                }
                return@withLock false
            }

            val workspace = resolveAuthorizedPlaintextWorkspace(message.recipientUserId, message.workspaceId)
            if (workspace == null) {
                val existing = storage.readState()
                if (existing != null && (existing.workspaceId == message.workspaceId || !existing.belongsTo(message.recipientUserId))) {
                    cancelDeferredFlushLocked()
                    storage.writeState(null)
                    presenter.cancel()
                }
                return@withLock false
            }

            val existing = storage.readState()
            if (existing != null &&
                existing.activityId == message.activityId &&
                message.updatedAt > 0L &&
                existing.updatedAt > message.updatedAt
            ) {
                return@withLock false
            }

            cancelDeferredFlushLocked()
            val nextRaw = message.toState(
                nowMs = nowMs,
                fallbackWorkspaceName = workspace.name,
                fallbackWorkspaceSlug = workspace.slug.orEmpty(),
            )
            if (nextRaw.lifecycle == ConversationActivityPolicy.ActivityLifecycle.DISMISSED) {
                storage.writeState(null)
                presenter.cancel()
                lastUpdateAtMs = nowMs
                return@withLock true
            }

            val next = if (existing != null &&
                existing.activityId == nextRaw.activityId &&
                nextRaw.lifecycle == ConversationActivityPolicy.ActivityLifecycle.ACTIVE
            ) {
                preserveMatchingResponseState(nextRaw, existing.items)
            } else {
                nextRaw
            }
            storage.writeState(next)
            presenter.show(next, message.recipientUserId)
            lastUpdateAtMs = nowMs
            true
        }
    }

    suspend fun handlePermissionAction(
        activityId: String,
        workspaceId: String,
        sessionId: String,
        requestId: String,
        action: String,
        recipientUserId: String,
    ): ConversationActivityPolicy.PermissionResponseState? {
        if (action != "allow" && action != "reject") return null
        if (activityId.isBlank() || workspaceId.isBlank() || sessionId.isBlank() || requestId.isBlank() || recipientUserId.isBlank()) {
            return null
        }

        val token: String = mutex.withLock {
            val existing = storage.readState() ?: return null
            if (existing.activityId != activityId || existing.workspaceId != workspaceId) return null
            if (!existing.belongsTo(recipientUserId)) return null
            val targetIndex = existing.items.indexOfFirst { it.id == sessionId && it.permissionRequestId == requestId }
            if (targetIndex < 0) return null

            if (workspaceModePin(workspaceId) == WorkspaceContentMode.E2EE) {
                storage.writeState(null)
                presenter.cancel()
                return null
            }

            val resolvedToken = resolvePermissionToken(recipientUserId, workspaceId)
            if (resolvedToken == null) {
                val failed = withPermissionResponseState(existing, sessionId, requestId, ConversationActivityPolicy.PermissionResponseState.FAILED, now())
                if (failed != null) {
                    storage.writeState(failed)
                    presenter.show(failed, recipientUserId)
                }
                return ConversationActivityPolicy.PermissionResponseState.FAILED
            }

            val sending = withPermissionResponseState(existing, sessionId, requestId, ConversationActivityPolicy.PermissionResponseState.SENDING, now())
            if (sending != null) {
                storage.writeState(sending)
                presenter.show(sending, recipientUserId)
            }
            resolvedToken
        }

        val outcome = try {
            permissionResponder.respond(token, activityId, workspaceId, sessionId, requestId, action)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            ConversationActivityPolicy.PermissionResponseState.FAILED
        }

        mutex.withLock {
            val current = storage.readState() ?: return outcome
            if (current.activityId != activityId || current.workspaceId != workspaceId) return outcome
            val updated = withPermissionResponseState(current, sessionId, requestId, outcome, now()) ?: return outcome
            storage.writeState(updated)
            presenter.show(updated, recipientUserId)
            lastUpdateAtMs = updated.updatedAt
        }
        return outcome
    }

    internal suspend fun reconcileFromCatalog(flushingForBackground: Boolean) {
        var deferMs: Long? = null
        mutex.withLock {
            val nowMs = now()
            val auth = authState.value
            val catalog = catalogState.value
            val user = auth.account
            val workspace = catalog.workspace
            val loading = catalog.phase == ConnectionPhase.CONNECTING || catalog.phase == ConnectionPhase.SYNCING

            if (waitingForPostResumeCatalogSync) {
                if (loading) sawLoadingAfterResume = true
                val revisionChanged = catalog.revision != resumeCatalogRevision
                val loadingSettled = sawLoadingAfterResume && !loading
                val graceElapsed = resumedAtMs?.let { (nowMs - it) >= POST_RESUME_SYNC_GRACE_MS } ?: true
                if (revisionChanged || loadingSettled || graceElapsed) {
                    clearPostResumeSyncWait()
                }
            }

            val existing = storage.readState()
            val workspaceMode = resolveWorkspaceMode(workspace)
            val existingWorkspaceMode = existing?.workspaceId?.let { id ->
                val pin = workspaceModePin(id)
                if (pin == WorkspaceContentMode.E2EE) WorkspaceContentMode.E2EE
                else user?.workspaces?.firstOrNull { it.id == id }?.contentMode ?: pin
            }
            val context = ConversationActivityPolicy.ReconcileContext(
                preferenceEnabled = isPreferenceEnabled(),
                systemAuthorized = presenter.areNotificationsEnabled(),
                userId = if (auth.verified && user != null) user.id else "",
                workspaceId = workspace?.id.orEmpty(),
                workspaceMode = workspaceMode,
                loading = loading || !auth.verified,
            )

            when (val plan = ConversationActivityPolicy.planExisting(existing, existingWorkspaceMode, context, nowMs)) {
                is ConversationActivityPolicy.ExistingPlan.Disabled -> {
                    cancelDeferredFlushLocked()
                    if (plan.dismissExisting) {
                        storage.writeState(null)
                        presenter.cancel()
                    }
                    return
                }
                is ConversationActivityPolicy.ExistingPlan.DeferReconcile -> {
                    cancelDeferredFlushLocked()
                    if (plan.dismissExisting) {
                        storage.writeState(null)
                        presenter.cancel()
                    }
                    return
                }
                is ConversationActivityPolicy.ExistingPlan.Ready -> {
                    if (plan.dismissExisting) {
                        storage.writeState(null)
                        presenter.cancel()
                    }
                    val currentExisting = if (plan.dismissExisting) null else existing
                    if (workspace == null || user == null) return

                    if (plan.keepActive && currentExisting != null && currentExisting.effectiveLifecycle(nowMs) != ConversationActivityPolicy.ActivityLifecycle.STALE) {
                        val staleCatalog = ConversationActivityPolicy.isCatalogStaleRelativeToExisting(
                            existingUpdatedAtMs = currentExisting.updatedAt,
                            catalogSyncedAtMs = catalog.syncedAt,
                            connected = catalog.phase == ConnectionPhase.LIVE,
                            nowMs = nowMs,
                            waitingForPostResumeCatalogSync = waitingForPostResumeCatalogSync,
                        )
                        if (staleCatalog) return
                    }

                    val snapshot = catalog.snapshot
                    val nextState = buildSummaryState(
                        userId = user.id,
                        workspace = workspace,
                        sessions = snapshot?.sessions.orEmpty(),
                        existingItems = if (plan.keepActive && currentExisting != null) currentExisting.items else emptyList(),
                        syncedAtMs = catalog.syncedAt,
                        nowMs = nowMs,
                    )

                    when (
                        ConversationActivityPolicy.endStrategy(
                            activeCount = nextState.statusCounts.activeCount,
                            hasItems = nextState.items.isNotEmpty(),
                            hasActiveActivity = plan.keepActive,
                            hasEndedSummary = plan.hasEndedSummary,
                        )
                    ) {
                        ConversationActivityPolicy.EndStrategy.DISMISS_IMMEDIATELY -> {
                            cancelDeferredFlushLocked()
                            if (currentExisting != null) {
                                storage.writeState(null)
                                presenter.cancel()
                            }
                            return
                        }
                        ConversationActivityPolicy.EndStrategy.KEEP_COMPLETED_SUMMARY -> {
                            cancelDeferredFlushLocked()
                            val ended = nextState.copy(
                                lifecycle = ConversationActivityPolicy.ActivityLifecycle.ENDED,
                                staleAtMs = 0L,
                            )
                            storage.writeState(ended)
                            presenter.show(ended, user.id)
                            lastUpdateAtMs = nowMs
                            return
                        }
                        ConversationActivityPolicy.EndStrategy.PRESERVE_ENDED_SUMMARY -> {
                            cancelDeferredFlushLocked()
                            return
                        }
                        ConversationActivityPolicy.EndStrategy.NONE -> Unit
                    }

                    if (plan.keepActive && currentExisting != null) {
                        when (
                            val decision = ConversationActivityPolicy.decideUpdate(
                                existing = currentExisting,
                                next = nextState,
                                nowMs = nowMs,
                                lastUpdateAtMs = lastUpdateAtMs,
                                inBackground = inBackground,
                                flushingForBackground = flushingForBackground,
                            )
                        ) {
                            ConversationActivityPolicy.UpdateDecision.Skip -> return
                            is ConversationActivityPolicy.UpdateDecision.DeferUpdate -> {
                                deferMs = decision.afterMs
                            }
                            ConversationActivityPolicy.UpdateDecision.UpdateNow -> {
                                cancelDeferredFlushLocked()
                                storage.writeState(nextState)
                                presenter.show(nextState, user.id)
                                lastUpdateAtMs = nowMs
                            }
                        }
                    } else {
                        // Avoid starting a brand-new host Live Update while already backgrounded;
                        // direct FCM data pushes own background starts.
                        if (inBackground) return
                        cancelDeferredFlushLocked()
                        storage.writeState(nextState)
                        presenter.show(nextState, user.id)
                        lastUpdateAtMs = nowMs
                    }
                }
            }
        }
        deferMs?.let { scheduleDeferredFlush(it) }
    }

    private suspend fun resolveAuthorizedPlaintextWorkspace(recipientUserId: String, workspaceId: String): Workspace? {
        val pinMode = workspaceModePin(workspaceId)
        if (pinMode == WorkspaceContentMode.E2EE) return null

        val auth = authState.value
        val account: Account?
        if (auth.verified && auth.account != null) {
            if (!isDirectPushActive()) return null
            if (auth.account.id != recipientUserId) return null
            account = auth.account
        } else {
            if (storage.readConfirmedProvider() != SharedPrefsLiveActivityStorage.PROVIDER_SELF_HOSTED) return null
            val cred = try { readStoredCredential() } catch (c: CancellationException) { throw c } catch (_: Exception) { null }
            if (cred == null) return null
            val saved = try { readStoredAccountContext() } catch (c: CancellationException) { throw c } catch (_: Exception) { null }
            val resolved = auth.account ?: saved?.account ?: return null
            if (resolved.id != recipientUserId) return null
            account = resolved
        }

        val workspace = account.workspaces.firstOrNull { it.id == workspaceId } ?: return null
        if (workspace.contentMode == WorkspaceContentMode.E2EE) return null
        val confirmedPlaintext = workspace.contentMode == WorkspaceContentMode.PLAINTEXT || pinMode == WorkspaceContentMode.PLAINTEXT
        return workspace.takeIf { confirmedPlaintext }
    }

    private suspend fun resolvePermissionToken(recipientUserId: String, workspaceId: String): String? {
        if (workspaceModePin(workspaceId) == WorkspaceContentMode.E2EE) return null
        authSnapshot()?.let { snap ->
            if (snap.accountId == recipientUserId && workspaceId in snap.plaintextWorkspaceIds) {
                return snap.token
            }
            return null
        }
        val saved = try { readStoredAccountContext() } catch (c: CancellationException) { throw c } catch (_: Exception) { null } ?: return null
        if (saved.account.id != recipientUserId) return null
        val ws = saved.account.workspaces.firstOrNull { it.id == workspaceId } ?: return null
        if (ws.contentMode == WorkspaceContentMode.E2EE) return null
        val confirmedPlaintext = ws.contentMode == WorkspaceContentMode.PLAINTEXT || workspaceModePin(workspaceId) == WorkspaceContentMode.PLAINTEXT
        if (!confirmedPlaintext) return null
        return try { readStoredCredential()?.token } catch (c: CancellationException) { throw c } catch (_: Exception) { null }
    }

    private fun resolveWorkspaceMode(workspace: Workspace?): WorkspaceContentMode {
        if (workspace == null) return WorkspaceContentMode.UNKNOWN
        val pin = workspaceModePin(workspace.id)
        if (pin == WorkspaceContentMode.E2EE || workspace.contentMode == WorkspaceContentMode.E2EE) {
            return WorkspaceContentMode.E2EE
        }
        if (workspace.contentMode == WorkspaceContentMode.PLAINTEXT || pin == WorkspaceContentMode.PLAINTEXT) {
            return WorkspaceContentMode.PLAINTEXT
        }
        return WorkspaceContentMode.UNKNOWN
    }

    private fun buildSummaryState(
        userId: String,
        workspace: Workspace,
        sessions: List<CatalogSession>,
        existingItems: List<ConversationActivityPolicy.ActivityItem>,
        syncedAtMs: Long?,
        nowMs: Long,
    ): ConversationActivityPolicy.LiveActivityState {
        var permission = 0
        var question = 0
        var running = 0
        var unread = 0
        val candidates = ArrayList<ConversationActivityPolicy.CandidateRow>()
        val byId = HashMap<String, Pair<CatalogSession, ConversationActivityPolicy.ActivityStatus>>()

        for (session in sessions) {
            if (session.archived || session.isTabClosed || session.userId != userId) continue
            val status: ConversationActivityPolicy.ActivityStatus
            val priority: Int
            when {
                session.status == "requestPermission" -> {
                    permission += 1
                    status = ConversationActivityPolicy.ActivityStatus.PERMISSION
                    priority = 1
                }
                session.status == "waiting" || session.awaitingUserSince != null -> {
                    question += 1
                    status = ConversationActivityPolicy.ActivityStatus.QUESTION
                    priority = 0
                }
                ChatListModel.attention(session.status) == ChatAttention.Running -> {
                    running += 1
                    status = ConversationActivityPolicy.ActivityStatus.RUNNING
                    priority = 2
                }
                ChatListModel.isUnread(session) -> {
                    unread += 1
                    status = ConversationActivityPolicy.ActivityStatus.UNREAD
                    priority = 3
                }
                else -> continue
            }
            val activityAt = session.lastMessageAt ?: 0L
            candidates.add(ConversationActivityPolicy.CandidateRow(session.id, status, priority, activityAt))
            byId[session.id] = session to status
        }

        val ordered = ConversationActivityPolicy.stabilizeOrder(candidates, existingItems, ConversationActivityPolicy.MAX_VISIBLE_ITEMS)
        val rawItems = ordered.mapNotNull { row ->
            val (session, status) = byId[row.id] ?: return@mapNotNull null
            val kind = ConversationActivityPolicy.normalizeAgentLogoKind(session.agentType ?: session.cliType ?: "agent")
            ConversationActivityPolicy.ActivityItem(
                id = session.id,
                status = status,
                title = session.title.trim().take(96),
                agentLogoKind = kind,
                agentLogoText = kind.take(2).uppercase(),
                updatedAt = row.activityAt,
            )
        }
        val mergedItems = ConversationActivityPolicy.preservingPermissionMetadata(rawItems, existingItems)
        val updatedAt = syncedAtMs ?: nowMs
        return ConversationActivityPolicy.LiveActivityState(
            activityId = ConversationActivityPolicy.expectedActivityId(workspace.id, userId),
            workspaceId = workspace.id,
            workspaceName = workspace.name,
            workspaceSlug = workspace.slug.orEmpty(),
            lifecycle = ConversationActivityPolicy.ActivityLifecycle.ACTIVE,
            totalCount = candidates.size,
            statusCounts = ConversationActivityPolicy.StatusCounts(permission, question, running, unread),
            items = mergedItems,
            updatedAt = updatedAt,
            staleAtMs = nowMs + ConversationActivityPolicy.DEFAULT_STALE_INTERVAL_MS,
        )
    }

    private fun preserveMatchingResponseState(
        next: ConversationActivityPolicy.LiveActivityState,
        existingItems: List<ConversationActivityPolicy.ActivityItem>,
    ): ConversationActivityPolicy.LiveActivityState {
        val byKey = existingItems
            .filter { it.permissionRequestId != null && it.permissionResponseState != null }
            .associateBy { it.id to it.permissionRequestId }
        if (byKey.isEmpty()) return next
        val items = next.items.map { item ->
            val existing = item.permissionRequestId?.let { byKey[item.id to it] }
            if (existing != null && item.permissionResponseState == null) {
                item.copy(permissionResponseState = existing.permissionResponseState)
            } else {
                item
            }
        }
        return next.copy(items = items)
    }

    private fun withPermissionResponseState(
        state: ConversationActivityPolicy.LiveActivityState,
        sessionId: String,
        requestId: String,
        responseState: ConversationActivityPolicy.PermissionResponseState,
        nowMs: Long,
    ): ConversationActivityPolicy.LiveActivityState? {
        var matched = false
        val updatedItems = state.items.map { item ->
            if (item.id == sessionId && item.permissionRequestId == requestId) {
                matched = true
                item.copy(permissionResponseState = responseState, updatedAt = nowMs)
            } else {
                item
            }
        }
        if (!matched) return null
        return state.copy(items = updatedItems, updatedAt = nowMs)
    }

    private fun scheduleDeferredFlush(delayMs: Long) {
        hasDeferredUpdate = true
        if (deferredJob?.isActive == true) return
        deferredJob = scope.launch {
            delay(maxOf(500L, delayMs))
            hasDeferredUpdate = false
            deferredJob = null
            reconcileFromCatalog(flushingForBackground = false)
        }
    }

    private fun cancelDeferredFlushLocked() {
        deferredJob?.cancel()
        deferredJob = null
        hasDeferredUpdate = false
    }

    private fun clearPostResumeSyncWait() {
        resumeCatalogRevision = null
        resumedAtMs = null
        sawLoadingAfterResume = false
        waitingForPostResumeCatalogSync = false
    }

    companion object {
        private const val POST_RESUME_SYNC_GRACE_MS = 10_000L
    }
}
