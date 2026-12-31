package app.lody.android.auth

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import app.lody.android.diagnostics.Diagnostics
import app.lody.android.diagnostics.DiagnosticsStore
import app.lody.android.runtime.*

data class AuthState(val account: Account? = null, val notice: String? = null, val busy: Boolean = false, val failure: String? = null, val verified: Boolean = false, val browserPending: Boolean = false)

/** Immutable snapshot of the active verified account for background image interceptors. */
internal data class AuthSnapshot(
    val epoch: Long,
    val accountId: String,
    val token: String,
    val plaintextWorkspaceIds: Set<String>,
) {
    override fun toString(): String =
        "AuthSnapshot(epoch=$epoch, accountId=$accountId, workspaces=${plaintextWorkspaceIds.size})"
}

/**
 * One serialized account operation. UI state never contains either kind of token.
 * [beforeAccountChange] receives `true` only when a signed-in account is being left (sign-out,
 * account switch, mid-session revocation); signing in from signed out and cold-start restores
 * report `false`, so state the signed-out user opened (a pending invite link) can survive.
 */
class AccountController(private val api: CloudAuthApi, private val store: CredentialStore, private val tasks: CoroutineScope, private val context: AccountContextStore? = null, private val beforeAccountChange: suspend (leavingSignedInAccount: Boolean) -> Unit = {}) {
    private val mutable = MutableStateFlow(AuthState())
    val state: StateFlow<AuthState> = mutable.asStateFlow()
    private var pending: Job? = null
    private var epoch = 0L
    private var modeRefresh: Job? = null
    private var credential: Credential? = null
    @Volatile private var snapshot: AuthSnapshot? = null
    private val grantCacheMutex = Mutex()
    internal var browserStore: BrowserAuthStore? = null
    internal var grantCache: StreamsGrantCache? = null
    internal var onEncryptedMembershipMissing: suspend (String) -> Unit = {}
    internal var onClearLocal: suspend () -> Unit = {}
    internal var onWorkspaceModeDegraded: suspend () -> Unit = {}
    internal var now: () -> Long = System::currentTimeMillis

    internal fun authSnapshot(): AuthSnapshot? = snapshot

    private fun resolvePlaintextWorkspaceIds(account: Account): Set<String> =
        account.workspaces.mapNotNull { ws ->
            val mode = api.workspaceMode(ws.id) ?: ws.contentMode
            ws.id.takeIf { mode == WorkspaceContentMode.PLAINTEXT }
        }.toSet()

    private fun publishAuthSnapshot() {
        val current = mutable.value
        val token = credential
        val account = current.account
        if (!current.verified || token == null || account == null) {
            snapshot = null
            return
        }
        snapshot = AuthSnapshot(
            epoch = epoch,
            accountId = account.id,
            token = token.token,
            plaintextWorkspaceIds = resolvePlaintextWorkspaceIds(account),
        )
    }

    fun browser(provider: BrowserProvider, open: (String) -> Unit): Job = operation {
        beforeAccountChange(credential != null); credential = null; snapshot = null; clearLocal()
        val store = browserStore ?: throw AuthFailure("not_configured")
        val flow = PendingBrowserAuth.create(now())
        try {
            withContext(NonCancellable) { store.write(flow) }
            currentCoroutineContext().ensureActive()
            open(flow.startUrl(provider))
            mutable.value = AuthState(browserPending = true)
        } catch (error: Exception) {
            withContext(NonCancellable) { store.clear() }
            throw error
        }
    }
    /** Invalid or stale callbacks cannot cancel/replace an active account operation. */
    fun browserCallback(raw: String): Job = tasks.launch {
        val callback = BrowserCallback.parse(raw) ?: return@launch
        val identity = epoch
        pending?.join()
        if (identity != epoch || state.value.account != null) return@launch
        val store = browserStore ?: return@launch
        val flow = try { store.read() } catch (_: Exception) { return@launch } ?: return@launch
        if (identity != epoch || callback.state != flow.state) return@launch
        operation {
            // Consume before exchange: no replay on process death or unknown network outcome.
            withContext(NonCancellable) { store.clear() }
            if (!flow.valid(now())) throw AuthFailure("auth_expired")
            val code = callback.code ?: throw AuthFailure("access_denied")
            val token = api.exchange(code, flow.verifier)
            currentCoroutineContext().ensureActive()
            accept(token)
        }.join()
    }
    internal fun watchWorkspaces(
        foreground: Flow<Boolean>,
        changes: (Credential) -> Flow<Unit>,
    ): Job = tasks.launch {
        combine(foreground, state) { visible, auth ->
            auth.account?.id?.takeIf { visible && auth.verified && !auth.busy }
        }.distinctUntilChanged().collectLatest { userId ->
            if (userId == null) return@collectLatest
            val token = credential ?: return@collectLatest
            var reconnectMs = 1000L
            var refreshPending = false
            changes(token)
                .onEach { reconnectMs = 1000L }
                .retryWhen { cause, _ ->
                    if (cause !is Exception || cause is CancellationException) return@retryWhen false
                    delay(reconnectMs)
                    reconnectMs = minOf(60_000L, reconnectMs * 2)
                    true
                }
                .catch { cause ->
                    // Convex has no native library for 32-bit x86.
                    if (cause !is LinkageError) throw cause
                }
                // The socket may never deliver its initial result. Read once per verified
                // foreground session, outside retryWhen so reconnects don't poll the list.
                .onStart { emit(Unit) }
                .onEach { refreshPending = true }
                .conflate()
                .collect {
                    // The first read also covers any initial results already queued.
                    // A signal arriving during the read still schedules another pass.
                    if (!refreshPending) return@collect
                    refreshPending = false
                    // Retry only a failed invalidation. No timer runs while synchronized.
                    var attempt = 0
                    do {
                        if (attempt > 0) delay(minOf(60_000L, 1000L shl minOf(attempt - 1, 6)))
                        try {
                            refreshMemberships(userId)
                            break
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { /* Keep the last account until the next read. */ }
                        attempt++
                        // Home has nothing to show until an empty list is confirmed, so keep asking.
                        val unresolved = state.value.account?.let { it.workspaces.isEmpty() && !it.workspacesConfirmed } == true
                    } while (attempt <= 3 || unresolved)
                }
        }
    }

    private suspend fun refreshMemberships(userId: String) {
        val captured = state.value.account?.takeIf { it.id == userId } ?: return
        val token = credential ?: return
        val identity = epoch
        var unconfirmed: AuthFailure? = null
        val rows = try {
            api.joinedWorkspaces(token, captured.workspaces)
        } catch (failure: AuthFailure) {
            if (failure.code != "workspace_list_unconfirmed") throw failure
            unconfirmed = failure
            emptyList()
        }
        currentCoroutineContext().ensureActive()
        // A concurrent create, rename, leave or account switch wins over this read.
        if (identity != epoch || credential !== token || !state.value.verified) return
        if (state.value.account !== captured) throw AuthFailure("workspace_list_changed")
        val confirmed = when {
            rows.isNotEmpty() -> captured.workspacesConfirmed
            unconfirmed == null -> true
            // An earlier confirmation covers a list that was already empty, not one that just became so.
            else -> captured.workspaces.isEmpty() && captured.workspacesConfirmed
        }
        if (rows == captured.workspaces && confirmed == captured.workspacesConfirmed) {
            unconfirmed?.let { throw it }
            return
        }
        val updated = captured.copy(workspaces = rows, workspacesConfirmed = confirmed)
        val previousPlaintext = snapshot?.plaintextWorkspaceIds.orEmpty()
        val ids = rows.mapTo(mutableSetOf()) { it.id }
        mutable.value = state.value.copy(account = updated)
        publishAuthSnapshot()
        val degraded = (previousPlaintext - snapshot?.plaintextWorkspaceIds.orEmpty()).isNotEmpty()
        val missing = captured.workspaces.filter { it.id !in ids }
        // Once published, finish the local transition even if the app backgrounds.
        withContext(NonCancellable) {
            for (row in missing) {
                if (identity != epoch) return@withContext
                if (row.contentMode == WorkspaceContentMode.E2EE) cache { onEncryptedMembershipMissing(row.id) }
            }
            if (identity != epoch) return@withContext
            if (missing.isNotEmpty()) clearCachedGrant()
            if (degraded && identity == epoch) cache { onWorkspaceModeDegraded() }
            if (identity == epoch && state.value.account === updated) cache { context?.saveAccount(updated) }
        }
        unconfirmed?.let { throw it }
    }

    fun refreshWorkspaceModes(): Job {
        modeRefresh?.takeIf { it.isActive }?.let { return it }
        val captured = state.value.account ?: return tasks.launch { }
        val token = credential ?: return tasks.launch { }
        val identity = epoch
        return tasks.launch {
            try {
                val rows = api.workspaceModes(token, captured.workspaces)
                currentCoroutineContext().ensureActive()
                val current = state.value.account
                if (epoch != identity || credential !== token || current?.id != captured.id) return@launch
                val previousPlaintext = snapshot?.plaintextWorkspaceIds.orEmpty()
                val modes = rows.associateBy { it.id }
                val updated = current.copy(workspaces = current.workspaces.map { row -> modes[row.id]?.let { row.copy(contentMode = it.contentMode, genesisHash = it.genesisHash) } ?: row })
                mutable.value = mutable.value.copy(account = updated)
                publishAuthSnapshot()
                val nextPlaintext = snapshot?.plaintextWorkspaceIds.orEmpty()
                if ((previousPlaintext - nextPlaintext).isNotEmpty()) {
                    cache { onWorkspaceModeDegraded() }
                }
                cache { context?.saveAccount(updated) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* A mode retry cannot revoke another workspace's verified account. */ }
        }.also { modeRefresh = it }
    }

    private fun operation(block: suspend () -> Unit): Job {
        modeRefresh?.cancel(); modeRefresh = null
        val previous = pending
        previous?.cancel()
        val identity = ++epoch
        snapshot = null
        mutable.value = AuthState(busy = true)
        return tasks.launch(start = CoroutineStart.UNDISPATCHED) {
            // Retain the predecessor drain even when an intermediate operation is cancelled.
            withContext(NonCancellable) { previous?.join() }
            currentCoroutineContext().ensureActive()
            if (identity != epoch) return@launch
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                val code = (error as? AuthFailure)?.code ?: "account_unavailable"
                Diagnostics.record(
                    category = "auth",
                    event = "operation_failed",
                    fields = buildMap {
                        DiagnosticsStore.normalizeCode(code)?.let { put("authCode", it) }
                    },
                )
                if (identity == epoch) mutable.value = mutable.value.copy(failure = code)
            } finally {
                if (identity == epoch) mutable.value = mutable.value.copy(busy = false)
            }
        }.also { pending = it }
    }
    fun login(email: String, password: String): Job = authenticate { api.email(email.trim(), password) }
    fun register(name: String, email: String, password: String): Job = authenticate {
        api.register(name.trim(), email.trim(), password)
    }
    /** SDK interaction runs inside the same cancellable serialized login operation. */
    fun google(acquire: suspend (String) -> String): Job = authenticate {
        val nonce = java.util.UUID.randomUUID().toString()
        val idToken = acquire(nonce)
        currentCoroutineContext().ensureActive()
        api.google(idToken, nonce)
    }
    fun sendVerification(email: String): Job = operation {
        browserStore?.clear()
        api.sendVerification(email.trim()); currentCoroutineContext().ensureActive(); mutable.value = AuthState(notice = "email_sent")
    }
    fun requestReset(email: String): Job = operation {
        browserStore?.clear()
        api.requestReset(email.trim()); currentCoroutineContext().ensureActive(); mutable.value = AuthState(notice = "email_sent")
    }
    private fun authenticate(acquire: suspend () -> Credential?): Job = operation {
        beforeAccountChange(credential != null); credential = null; snapshot = null; clearLocal()
        val token = acquire()
        currentCoroutineContext().ensureActive()
        if (token == null) { mutable.value = AuthState(notice = "verify_email"); return@operation }
        accept(token)
    }
    private suspend fun accept(token: Credential) {
        val account = api.account(token)
        currentCoroutineContext().ensureActive()
        var persisted = false
        try {
            withContext(NonCancellable) { clearCachedGrant(); store.write(token); persisted = true; cache { context?.saveAccount(account) } }
            currentCoroutineContext().ensureActive()
            credential = token
            mutable.value = AuthState(account = account, verified = true)
            publishAuthSnapshot()
        } catch (error: CancellationException) {
            credential = null
            snapshot = null
            if (persisted) withContext(NonCancellable) { clearLocal() }
            throw error
        }
    }
    fun cancel(): Job = operation { beforeAccountChange(credential != null); credential = null; snapshot = null; clearLocal(); mutable.value = AuthState() }

    /** Android may restore Activity state into a fresh process. Any prior account operation owns this process's state. */
    internal fun restoreIfUninitialized() {
        if (epoch == 0L) restore()
    }

    /**
     * Re-establishes the saved account. This is not an account change, so the account-change
     * teardown stays away: drafts, the outbox and picked-picture copies belong to the same account
     * and must survive a process restart. A missing, unreadable or revoked credential still tears
     * that local state down.
     */
    fun restore(): Job = operation {
        credential = null; snapshot = null
        val saved = try { store.read() } catch (cancelled: CancellationException) { throw cancelled } catch (error: Exception) {
            withContext(NonCancellable) { beforeAccountChange(false) }
            context?.clear(); clearCachedGrant(); throw error
        }
        if (saved == null) {
            withContext(NonCancellable) { beforeAccountChange(false) }
            context?.clear()
            clearCachedGrant()
            cache { onWorkspaceModeDegraded() }
            val flow = browserStore?.read()
            if (flow != null && flow.valid(now())) mutable.value = AuthState(browserPending = true)
            else browserStore?.clear()
            return@operation
        }
        val cached = cache { context?.readContext() }
        if (cached != null) mutable.value = AuthState(account = cached.account, busy = true)

        try {
            val account = api.account(saved)
            currentCoroutineContext().ensureActive()
            val previousAccount = cached?.account
            val accountChanged = previousAccount != null && previousAccount.id != account.id
            val previousPlaintext = previousAccount?.workspaces
                ?.filter { it.contentMode == WorkspaceContentMode.PLAINTEXT }
                ?.map { it.id }
                ?.toSet()
                .orEmpty()
            val nextPlaintext = resolvePlaintextWorkspaceIds(account)
            val degraded = accountChanged || (previousPlaintext - nextPlaintext).isNotEmpty()
            cache { context?.saveAccount(account) }
            currentCoroutineContext().ensureActive()
            credential = saved; mutable.value = AuthState(account = account, verified = true)
            publishAuthSnapshot()
            if (degraded) cache { onWorkspaceModeDegraded() }
        } catch (error: AuthFailure) {
            if (error.code == "auth_expired") {
                snapshot = null
                mutable.value = AuthState()
                withContext(NonCancellable) { try { beforeAccountChange(false) } finally { clearLocal() } }
            }
            throw error
        }
    }
    fun logout(): Job = operation {
        val old = credential
        credential = null
        snapshot = null
        withContext(NonCancellable) { try { beforeAccountChange(true) } finally { clearLocal() } }
        mutable.value = AuthState()
        if (old != null) try { api.signOut(old) } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { mutable.value = AuthState(failure = "local_logout_complete_server_unavailable") }
    }
    suspend fun grant(scope: RuntimeScope, allowCached: Boolean = false): ShortLivedGrant {
        val identity = epoch
        val account = state.value.account
        val token = credential
        if (!state.value.verified || account?.id != scope.accountId || account.workspaces.none { it.id == scope.workspaceId } || token == null) throw AuthFailure("account_changed")
        requirePlaintext(scope)
        if (allowCached) {
            val cached = grantCacheMutex.withLock { cache { grantCache?.read(scope, token.token) } }
            currentCoroutineContext().ensureActive()
            if (epoch != identity || credential !== token) throw AuthFailure("account_changed")
            requirePlaintext(scope)
            if (cached != null) {
                ConnectionTrace.mark("grant_cache_hit")
                return cached
            }
        } else {
            clearCachedGrant()
            currentCoroutineContext().ensureActive()
            if (epoch != identity || credential !== token) throw AuthFailure("account_changed")
        }
        val result = try { api.grant(token, scope.workspaceId) }
        catch (error: AuthFailure) {
            Diagnostics.record(
                category = "auth",
                event = "grant_failed",
                fields = buildMap {
                    put("workspace", DiagnosticsStore.correlation(scope.workspaceId))
                    DiagnosticsStore.normalizeCode(error.code)?.let { put("authCode", it) }
                },
            )
            if (error.code == "auth_expired" && epoch == identity && credential === token) {
                // Do not await this job: teardown cancels the runtime that requested the grant.
                operation {
                    credential = null
                    snapshot = null
                    withContext(NonCancellable) { try { beforeAccountChange(true) } finally { clearLocal() } }
                    mutable.value = AuthState(failure = "auth_expired")
                }
            }
            throw error
        }
        currentCoroutineContext().ensureActive()
        if (epoch != identity || credential !== token) throw AuthFailure("account_changed")
        val currentAccount = state.value.account
        if (!state.value.verified || currentAccount?.id != scope.accountId || currentAccount.workspaces.none { it.id == scope.workspaceId }) {
            throw AuthFailure("account_changed")
        }
        requirePlaintext(scope)
        grantCacheMutex.withLock {
            val activeAccount = state.value.account
            if (epoch == identity && credential === token && state.value.verified &&
                activeAccount?.id == scope.accountId &&
                activeAccount.workspaces.any { it.id == scope.workspaceId }
            ) {
                cache { grantCache?.save(scope, token.token, result) }
            }
        }
        return result
    }
    suspend fun clearCachedGrant() {
        grantCacheMutex.withLock {
            cache { grantCache?.clear() }
        }
    }
    suspend fun members(scope: RuntimeScope): List<WorkspaceMember> = withVerifiedAccount(scope) { api.members(it, scope.workspaceId) }
    internal suspend fun <T> withVerifiedIdentity(userId: String, block: suspend (Credential) -> T): T {
        val identity = epoch
        val token = credential ?: throw AuthFailure("account_changed")
        if (!state.value.verified || state.value.account?.id != userId) throw AuthFailure("account_changed")
        val result = block(token)
        currentCoroutineContext().ensureActive()
        if (epoch != identity || credential !== token) throw AuthFailure("account_changed")
        return result
    }
    internal suspend fun <T> withVerifiedAccount(scope: RuntimeScope, block: suspend (Credential) -> T): T =
        withVerifiedWorkspace(scope, requirePlaintext = true, block = block)

    /**
     * Runs [block] only while [scope] belongs to the active verified account and workspace, fencing
     * against account switches both before and after suspension. Pass `requirePlaintext = false` for
     * organization metadata/role reads, edits, and E2EE deletion that do not require plaintext runtime admission.
     */
    internal suspend fun <T> withVerifiedWorkspace(
        scope: RuntimeScope,
        requirePlaintext: Boolean = true,
        block: suspend (Credential) -> T,
    ): T {
        val identity = epoch
        val token = credential ?: throw AuthFailure("account_changed")
        val account = state.value.account
        if (!state.value.verified || account?.id != scope.accountId || account.workspaces.none { it.id == scope.workspaceId }) {
            throw AuthFailure("account_changed")
        }
        if (requirePlaintext) requirePlaintext(scope)
        val result = block(token)
        currentCoroutineContext().ensureActive()
        if (epoch != identity || credential !== token) throw AuthFailure("account_changed")
        if (requirePlaintext) requirePlaintext(scope)
        return result
    }

    /**
     * After the server confirmed creating [workspace]: classifies its content mode, appends it to
     * the signed-in account if the account and credential still match, persists the account cache
     * under `NonCancellable`, and returns the classified workspace for immediate selection.
     */
    suspend fun adoptCreatedWorkspace(userId: String, workspace: Workspace): Workspace? {
        val identity = epoch
        val token = credential ?: return null
        if (!state.value.verified || state.value.account?.id != userId) return null
        val classified = try {
            api.workspaceModes(token, listOf(workspace)).firstOrNull { it.id == workspace.id } ?: workspace
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            workspace
        }
        currentCoroutineContext().ensureActive()
        val current = state.value.account
        if (epoch != identity || credential !== token || !state.value.verified || current?.id != userId) return null
        val nextList = if (current.workspaces.any { it.id == classified.id }) {
            current.workspaces.map { if (it.id == classified.id) classified else it }
        } else {
            current.workspaces + classified
        }
        val updated = current.copy(workspaces = nextList)
        mutable.value = mutable.value.copy(account = updated)
        publishAuthSnapshot()
        withContext(NonCancellable) { cache { context?.saveAccount(updated) } }
        return classified
    }

    /**
     * After the server confirmed updating a workspace's name or icon: updates the workspace entry
     * in place while preserving its classified `contentMode` and `genesisHash`.
     */
    suspend fun replaceWorkspaceMetadata(scope: RuntimeScope, name: String? = null, image: String? = null) {
        val identity = epoch
        val token = credential ?: return
        val current = state.value.account?.takeIf { state.value.verified && it.id == scope.accountId } ?: return
        if (current.workspaces.none { it.id == scope.workspaceId }) return
        val updated = current.copy(workspaces = current.workspaces.map { row ->
            if (row.id != scope.workspaceId) row
            else row.copy(name = name ?: row.name, image = image ?: row.image)
        })
        if (epoch != identity || credential !== token) return
        mutable.value = mutable.value.copy(account = updated)
        publishAuthSnapshot()
        withContext(NonCancellable) { cache { context?.saveAccount(updated) } }
    }

    /**
     * After the server confirmed leaving or deleting [scope]'s workspace: [before] moves the
     * selection to the returned fallback first, then the account drops the workspace and finishes
     * cache/grant cleanup under `NonCancellable` so UI unmount cannot abort teardown.
     */
    suspend fun forgetWorkspace(scope: RuntimeScope, before: (Workspace?) -> Unit) {
        val identity = epoch
        val token = credential ?: return
        val current = state.value.account?.takeIf { state.value.verified && it.id == scope.accountId } ?: return
        if (current.workspaces.none { it.id == scope.workspaceId }) return
        val hadPlaintext = scope.workspaceId in snapshot?.plaintextWorkspaceIds.orEmpty()
        val updated = current.copy(workspaces = current.workspaces.filter { it.id != scope.workspaceId })
        if (epoch != identity || credential !== token) return
        before(updated.workspaces.firstOrNull())
        mutable.value = mutable.value.copy(account = updated)
        publishAuthSnapshot()
        withContext(NonCancellable) {
            if (hadPlaintext) cache { onWorkspaceModeDegraded() }
            clearCachedGrant()
            cache { context?.saveAccount(updated) }
        }
    }
    fun requirePlaintext(scope: RuntimeScope) {
        val workspace = state.value.account?.takeIf { it.id == scope.accountId }?.workspaces?.firstOrNull { it.id == scope.workspaceId } ?: throw AuthFailure("account_changed")
        val mode = api.workspaceMode(scope.workspaceId) ?: workspace.contentMode
        when (mode) {
            WorkspaceContentMode.PLAINTEXT -> Unit
            WorkspaceContentMode.E2EE -> throw AuthFailure("workspace_e2ee_unsupported")
            else -> throw AuthFailure("workspace_mode_unconfirmed")
        }
    }

    /** Admits classified workspaces (`PLAINTEXT` or `E2EE`) when the Rust runtime switch is enabled. */
    fun requireRuntimeAllowed(scope: RuntimeScope): WorkspaceContentMode {
        val workspace = state.value.account?.takeIf { it.id == scope.accountId }?.workspaces?.firstOrNull { it.id == scope.workspaceId } ?: throw AuthFailure("account_changed")
        val mode = api.workspaceMode(scope.workspaceId) ?: workspace.contentMode
        return when (mode) {
            WorkspaceContentMode.PLAINTEXT, WorkspaceContentMode.E2EE -> mode
            WorkspaceContentMode.UNKNOWN -> throw AuthFailure("workspace_mode_unconfirmed")
        }
    }
    private suspend fun clearLocal() {
        try { browserStore?.clear() } finally {
            try { clearCachedGrant() } finally {
                try { store.clear() } finally {
                    try { context?.clear() } finally { cache { onClearLocal() } }
                }
            }
        }
    }
    private suspend fun <T> cache(block: suspend () -> T): T? = try { block() }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { null }

}
