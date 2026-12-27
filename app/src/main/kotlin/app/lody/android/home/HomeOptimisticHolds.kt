package app.lody.android.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.StatusClock
import app.lody.android.runtime.StatusTier
import app.lody.android.runtime.StatusView
import app.lody.android.runtime.StatusViewCommand
import app.lody.android.runtime.StatusViewLayout
import app.lody.android.runtime.StatusViewPinGroup
import app.lody.android.runtime.StatusViewRow
import app.lody.android.runtime.StatusViewScope
import app.lody.android.runtime.StatusViewTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Workspace-scoped key for optimistic holds so holds apply across My tasks / Team tasks within the
 * same workspace and never leak across account or workspace switches.
 */
internal fun workspaceHoldKey(userId: String?, workspaceId: String?): String {
    val user = userId.orEmpty()
    val workspace = workspaceId.orEmpty()
    return if (user.isEmpty() && workspace.isEmpty()) "" else "$user\u0000$workspace"
}

private fun reachableIds(root: String, childrenByOwner: Map<String, List<String>>): Set<String> {
    val visited = linkedSetOf<String>()
    val queue = ArrayDeque<String>()
    queue.add(root)
    while (queue.isNotEmpty()) {
        val current = queue.removeFirst()
        if (!visited.add(current)) continue
        childrenByOwner[current]?.let(queue::addAll)
    }
    return visited
}

/**
 * All sessions affected when archiving or unarchiving [sessionId] (mirrors `lifecycleSessionIds`
 * in `cloud-runtime/src/runtime/archive-session.ts`, distinct from `statusView.parents`).
 */
internal fun archiveLifecycleIds(sessions: List<CatalogSession>, sessionId: String): Set<String> {
    val childrenByOwner = mutableMapOf<String, MutableList<String>>()
    for (session in sessions) {
        for (owner in listOfNotNull(session.parentSessionId, session.openedBySessionId, session.openedByRootSessionId)) {
            if (owner.isNotEmpty() && owner != session.id) {
                childrenByOwner.getOrPut(owner) { mutableListOf() }.add(session.id)
            }
        }
    }
    return reachableIds(sessionId, childrenByOwner)
}

/** Phase of an [OptimisticHold], preventing illegal combinations of acknowledgement and misses. */
internal sealed interface HoldPhase {
    data object InFlight : HoldPhase
    data class Acknowledged(
        val lastCheckedSnapshot: CatalogSnapshot?,
        val missedCatalogs: Int = 0,
    ) : HoldPhase
}

/** An explicit user status, pin, move, or archive action held optimistically over the published catalog. */
internal sealed interface HoldAction {
    val sessionId: String
    val ids: Set<String>
    val isArchive: Boolean get() = false

    data class Settle(
        override val sessionId: String,
        override val ids: Set<String> = setOf(sessionId),
    ) : HoldAction

    data class Snooze(
        override val sessionId: String,
        val until: Long,
        override val ids: Set<String> = setOf(sessionId),
    ) : HoldAction

    data class MoveToFocus(
        override val sessionId: String,
        override val ids: Set<String> = setOf(sessionId),
    ) : HoldAction

    data class SetPinned(
        override val sessionId: String,
        val pinned: Boolean,
    ) : HoldAction {
        override val ids: Set<String> get() = setOf(sessionId)
    }

    data class Move(
        val command: StatusViewCommand.Move,
    ) : HoldAction {
        override val sessionId: String get() = command.sessionId
        override val ids: Set<String> get() = setOf(command.sessionId)
    }

    data class Archive(
        override val sessionId: String,
        val archived: Boolean,
        override val ids: Set<String> = setOf(sessionId),
    ) : HoldAction {
        override val isArchive: Boolean get() = true
    }

    /** Multi-step command sequence for one session (e.g., Undo restoring Focus then Pin). */
    data class Sequence(
        override val sessionId: String,
        val steps: List<HoldAction>,
    ) : HoldAction {
        override val ids: Set<String> get() = steps.flatMapTo(LinkedHashSet()) { it.ids }
    }

    companion object {
        private fun targetIds(sessionId: String, includeOpened: Boolean, openedIds: Collection<String>): Set<String> =
            if (includeOpened) setOf(sessionId) + openedIds else setOf(sessionId)

        fun fromCommand(
            command: StatusViewCommand,
            openedIds: Collection<String> = emptyList(),
        ): HoldAction? = when (command) {
            is StatusViewCommand.Settle -> Settle(command.sessionId, targetIds(command.sessionId, command.includeOpened, openedIds))
            is StatusViewCommand.Snooze -> Snooze(command.sessionId, command.until, targetIds(command.sessionId, command.includeOpened, openedIds))
            is StatusViewCommand.MoveToFocus -> MoveToFocus(command.sessionId, targetIds(command.sessionId, command.includeOpened, openedIds))
            is StatusViewCommand.SetPinned -> SetPinned(command.sessionId, command.pinned)
            is StatusViewCommand.Move -> Move(command)
            is StatusViewCommand.CreateSection,
            is StatusViewCommand.RenameSection,
            is StatusViewCommand.DeleteSection,
            is StatusViewCommand.MoveSection,
            is StatusViewCommand.SetParent -> null
        }
    }
}

/**
 * An in-flight or acknowledged command applied directly on top of the runtime's published catalog
 * until confirmed, rejected/failed, superseded, or timed out (5 s safety). Native code never
 * classifies or sorts Focus/Pinned arbitrarily; this only places the explicitly commanded row(s).
 */
internal data class OptimisticHold(
    val token: Long,
    val workspaceKey: String,
    val scope: StatusViewScope = StatusViewScope.Team,
    val action: HoldAction,
    val baseSnapshot: CatalogSnapshot? = null,
    val phase: HoldPhase = HoldPhase.InFlight,
    val nowMs: Long = baseSnapshot?.statusView?.nowMs ?: 0L,
) {
    fun apply(snapshot: CatalogSnapshot): CatalogSnapshot {
        if (action is HoldAction.Sequence) {
            return action.steps.fold(snapshot) { current, step ->
                copy(action = step).apply(current)
            }
        }
        val sessionsById = snapshot.sessions.associateBy { it.id }
        val updatedSessions = applySessions(snapshot.sessions)
        val view = snapshot.statusView ?: return snapshot.copy(sessions = updatedSessions)
        if (action is HoldAction.Archive && !action.archived) return snapshot.copy(sessions = updatedSessions)
        val parents = view.parents.orEmpty()
        return snapshot.copy(
            sessions = updatedSessions,
            statusView = view.copy(
                mine = apply(view.mine, sessionsById, parents),
                team = apply(view.team, sessionsById, parents),
            ),
        )
    }

    fun apply(
        layout: StatusViewLayout,
        sessionsById: Map<String, CatalogSession> = emptyMap(),
        parents: Map<String, String> = emptyMap(),
    ): StatusViewLayout {
        if (action is HoldAction.Archive) {
            return if (action.archived) extractFromLayout(layout, action.ids, sessionsById).layout else layout
        }
        val rootSession = sessionsById[action.sessionId]
        val carriedInPinned = rootSession?.pinned == false && isNestedInPinned(layout, action.sessionId) &&
            indexRows(layout)[action.sessionId]?.followsParent != true
        return when (action) {
            is HoldAction.Settle -> {
                if (carriedInPinned) return layout
                moveTierRows(layout, action.sessionId, action.ids, StatusTier.Settled, snoozedUntil = null, sessionsById)
            }
            is HoldAction.Snooze -> {
                if (carriedInPinned) return layout
                moveTierRows(layout, action.sessionId, action.ids, StatusTier.Later, snoozedUntil = action.until, sessionsById)
            }
            is HoldAction.MoveToFocus -> {
                if (carriedInPinned) return layout
                moveTierRows(layout, action.sessionId, action.ids, StatusTier.Focus, snoozedUntil = null, sessionsById)
            }
            is HoldAction.SetPinned -> {
                if (action.pinned) {
                    if (layout.pinned.any { it.sectionId == null && it.rows.any { row -> row.id == action.sessionId } }) return layout
                    relocateRow(layout, action.sessionId, StatusViewTarget.Pinned(null), atFrontWhenNoBeforeId = true, sessionsById = sessionsById, parents = parents)
                } else {
                    if (indexRows(layout)[action.sessionId]?.tier != StatusTier.Pinned) return layout
                    relocateRow(layout, action.sessionId, StatusViewTarget.Focus, atFrontWhenNoBeforeId = true, sessionsById = sessionsById, parents = parents)
                }
            }
            is HoldAction.Move -> relocateRow(
                layout,
                action.command.sessionId,
                action.command.to,
                beforeId = action.command.beforeId,
                atFrontWhenNoBeforeId = false,
                sessionsById = sessionsById,
                parents = parents,
            )
            is HoldAction.Sequence -> action.steps.fold(layout) { current, step ->
                copy(action = step).apply(current, sessionsById, parents)
            }
            is HoldAction.Archive -> layout
        }
    }

    fun isConfirmed(snapshot: CatalogSnapshot): Boolean {
        val sessionsById = snapshot.sessions.associateBy { it.id }
        val rootSession = sessionsById[action.sessionId] ?: return true
        if (action is HoldAction.Archive) {
            if (rootSession.archived != action.archived) return false
            return action.ids.all { id -> sessionsById[id]?.let { it.archived == action.archived } ?: true }
        }
        if (rootSession.archived) return true
        val layout = snapshot.statusView?.let { if (scope == StatusViewScope.Mine) it.mine else it.team }
        val flat = layout?.let(::indexRows)
        val carriedInPinned = !rootSession.pinned && flat?.get(action.sessionId)?.let { it.tier == StatusTier.Pinned && !it.followsParent } == true
        val viewNowMs = snapshot.statusView?.nowMs
        return when (action) {
            is HoldAction.Settle -> confirmTier(
                sessionId = action.sessionId,
                ids = action.ids,
                tier = StatusTier.Settled,
                carriedInPinned = carriedInPinned,
                sessionsById = sessionsById,
                flat = flat,
                sessionMatches = { it.settledAt != null },
                fallbackMatches = { rootSession.settledAt != null && !rootSession.pinned },
            )
            is HoldAction.Snooze -> {
                if (viewNowMs != null && viewNowMs >= action.until) return true
                confirmTier(
                    sessionId = action.sessionId,
                    ids = action.ids,
                    tier = StatusTier.Later,
                    carriedInPinned = carriedInPinned,
                    sessionsById = sessionsById,
                    flat = flat,
                    sessionMatches = { it.snoozedUntil == action.until },
                    fallbackMatches = { rootSession.snoozedUntil == action.until },
                    rowMatches = { it.snoozedUntil == action.until },
                )
            }
            is HoldAction.MoveToFocus -> confirmTier(
                sessionId = action.sessionId,
                ids = action.ids,
                tier = StatusTier.Focus,
                carriedInPinned = carriedInPinned,
                sessionsById = sessionsById,
                flat = flat,
                sessionMatches = { it.settledAt == null && (it.snoozedUntil == null || (viewNowMs != null && it.snoozedUntil <= viewNowMs)) },
                fallbackMatches = { rootSession.settledAt == null && rootSession.snoozedUntil == null },
                // A row restored to its parent stands wherever that parent does.
                tierMatches = { if (it.followsParent) it.tier != StatusTier.Settled else it.tier == StatusTier.Focus },
            )
            is HoldAction.SetPinned -> {
                if (rootSession.pinned != action.pinned || rootSession.pinSectionId != null) return false
                if (layout == null) return true
                if (action.pinned) layout.pinned.any { group ->
                    group.sectionId == null && flattenRows(group.rows).any { it.id == action.sessionId }
                } else flat?.get(action.sessionId)?.tier != StatusTier.Pinned
            }
            is HoldAction.Move -> {
                if (layout == null) return true
                if (landed(layout, action.command)) return true
                if (phase !is HoldPhase.Acknowledged) return false
                val baseLayout = baseSnapshot?.statusView?.let { if (scope == StatusViewScope.Mine) it.mine else it.team }
                baseLayout != null && placement(layout, action.command.sessionId) != placement(baseLayout, action.command.sessionId)
            }
            is HoldAction.Sequence -> {
                if (action.steps.isEmpty()) true
                else {
                    val finalConfirmed = copy(action = action.steps.last()).isConfirmed(snapshot)
                    finalConfirmed && action.steps.dropLast(1).all { prior ->
                        when (prior) {
                            is HoldAction.MoveToFocus -> prior.ids.all { id ->
                                val session = sessionsById[id] ?: return@all true
                                session.settledAt == null && (session.snoozedUntil == null || (viewNowMs != null && session.snoozedUntil <= viewNowMs))
                            }
                            else -> true
                        }
                    }
                }
            }
            is HoldAction.Archive -> true
        }
    }

    private fun applySessions(sessions: List<CatalogSession>): List<CatalogSession> {
        if (action is HoldAction.Sequence) {
            return action.steps.fold(sessions) { current, step ->
                copy(action = step).applySessions(current)
            }
        }
        val effectiveNow = maxOf(nowMs, 1L)
        return sessions.map { session ->
            when (action) {
                is HoldAction.Archive -> {
                    if (session.id !in action.ids) session
                    else session.copy(archived = action.archived, status = if (action.archived) "idle" else session.status)
                }
                is HoldAction.Settle -> {
                    if (session.id !in action.ids) session
                    else session.copy(
                        settledAt = maxOf(effectiveNow, session.lastMessageAt ?: 0L),
                        snoozedUntil = null,
                        pinned = false,
                        pinSectionId = null,
                    )
                }
                is HoldAction.Snooze -> {
                    if (session.id !in action.ids) session
                    else session.copy(snoozedUntil = action.until, settledAt = null, pinned = false, pinSectionId = null)
                }
                is HoldAction.MoveToFocus -> {
                    if (session.id !in action.ids) session
                    else session.copy(
                        pinned = false, pinSectionId = null,
                        settledAt = null,
                        snoozedUntil = session.snoozedUntil?.takeIf { nowMs > 0L && it <= nowMs },
                        focusRestoredAt = maxOf(effectiveNow, session.focusRestoredAt ?: 0L),
                    )
                }
                is HoldAction.SetPinned -> {
                    if (session.id != action.sessionId) session
                    else session.copy(pinned = action.pinned, pinSectionId = null, settledAt = null, snoozedUntil = null)
                }
                is HoldAction.Move -> {
                    if (session.id != action.sessionId) session
                    else {
                        val expiredSnooze = session.snoozedUntil?.takeIf { nowMs > 0L && it <= nowMs }
                        when (val to = action.command.to) {
                            StatusViewTarget.Focus -> session.copy(
                                pinned = false,
                                pinSectionId = null,
                                settledAt = null,
                                snoozedUntil = expiredSnooze,
                                focusRestoredAt = maxOf(effectiveNow, session.focusRestoredAt ?: 0L),
                            )
                            is StatusViewTarget.Pinned -> session.copy(
                                pinned = true,
                                settledAt = null, snoozedUntil = null,
                                pinSectionId = to.sectionId,
                            )
                        }
                    }
                }
                is HoldAction.Sequence -> session
            }
        }
    }
}

/** Immutable collection of active optimistic status and archive holds. */
internal data class HomeOptimisticHolds(
    val nextToken: Long = 1L,
    val entries: List<OptimisticHold> = emptyList(),
) {
    val isEmpty: Boolean get() = entries.isEmpty()

    fun containsToken(token: Long): Boolean = entries.any { it.token == token }

    fun add(
        workspaceKey: String,
        action: HoldAction,
        baseSnapshot: CatalogSnapshot?,
        scope: StatusViewScope = StatusViewScope.Team,
        nowMs: Long = baseSnapshot?.statusView?.nowMs ?: 0L,
    ): Pair<HomeOptimisticHolds, Long> {
        val normalizedAction = if (action is HoldAction.Archive && action.ids.isEmpty()) {
            action.copy(ids = setOf(action.sessionId))
        } else {
            action
        }
        val token = nextToken
        val hold = OptimisticHold(
            token = token,
            workspaceKey = workspaceKey,
            scope = scope,
            action = normalizedAction,
            baseSnapshot = baseSnapshot,
            nowMs = nowMs,
        )
        val filtered = entries.filterNot {
            it.workspaceKey == workspaceKey &&
                it.action.sessionId == normalizedAction.sessionId &&
                it.action.isArchive == normalizedAction.isArchive
        }
        return copy(nextToken = token + 1, entries = filtered + hold) to token
    }

    fun acknowledge(
        token: Long,
        currentSnapshot: CatalogSnapshot?,
        workspaceKey: String?,
    ): HomeOptimisticHolds {
        val marked = copy(
            entries = entries.map { hold ->
                if (hold.token != token) hold
                else hold.copy(
                    phase = HoldPhase.Acknowledged(
                        lastCheckedSnapshot = if (hold.action.isArchive) null else currentSnapshot ?: hold.baseSnapshot,
                    ),
                )
            },
        )
        return marked.reconcile(currentSnapshot, workspaceKey)
    }

    fun release(token: Long): HomeOptimisticHolds {
        if (entries.none { it.token == token }) return this
        return copy(entries = entries.filterNot { it.token == token })
    }

    fun reconcile(snapshot: CatalogSnapshot?, workspaceKey: String?): HomeOptimisticHolds {
        if (entries.isEmpty()) return this
        val next = entries.mapNotNull { hold ->
            if (workspaceKey != null && hold.workspaceKey != workspaceKey) return@mapNotNull null
            if (snapshot == null) return@mapNotNull hold
            val phase = hold.phase
            val canConfirm = phase is HoldPhase.Acknowledged || hold.baseSnapshot != snapshot
            if (canConfirm && hold.isConfirmed(snapshot)) {
                null
            } else if (hold.action is HoldAction.Move && phase is HoldPhase.Acknowledged && snapshot != phase.lastCheckedSnapshot) {
                val nextMisses = phase.missedCatalogs + 1
                if (nextMisses >= MOVE_HOLD_MISSES) null
                else hold.copy(phase = HoldPhase.Acknowledged(lastCheckedSnapshot = snapshot, missedCatalogs = nextMisses))
            } else {
                hold
            }
        }
        return if (next == entries) this else copy(entries = next)
    }

    fun apply(snapshot: CatalogSnapshot?, workspaceKey: String?): CatalogSnapshot? {
        if (snapshot == null || workspaceKey.isNullOrEmpty() || entries.isEmpty()) return snapshot
        var current = snapshot
        var changed = false
        for (hold in entries) {
            if (hold.workspaceKey != workspaceKey) continue
            current = hold.apply(current!!)
            changed = true
        }
        return if (changed) current else snapshot
    }

    companion object {
        const val HOLD_TIMEOUT_MS = 5_000L
        const val MOVE_HOLD_MISSES = 2
    }
}

/** Compose-observable controller managing optimistic holds and 5 s acknowledgement safety timeouts. */
@Stable
internal class HomeOptimisticHoldController(
    private val coroutineScope: CoroutineScope,
    initialWorkspaceKey: String = "",
    initialSnapshot: CatalogSnapshot? = null,
) {
    var state by mutableStateOf(HomeOptimisticHolds())
        private set

    var confirmedSnapshot by mutableStateOf(initialSnapshot)
        private set

    private var currentWorkspaceKey: String = initialWorkspaceKey
    private val timeoutJobs = mutableMapOf<Long, Job>()

    fun syncContext(workspaceKey: String, snapshot: CatalogSnapshot?) {
        currentWorkspaceKey = workspaceKey
        confirmedSnapshot = snapshot
    }

    fun reconcile(workspaceKey: String, snapshot: CatalogSnapshot?) {
        currentWorkspaceKey = workspaceKey
        confirmedSnapshot = snapshot
        updateState(state.reconcile(snapshot, workspaceKey))
    }

    fun apply(snapshot: CatalogSnapshot?, workspaceKey: String): CatalogSnapshot? =
        state.apply(snapshot, workspaceKey)

    private fun updateState(next: HomeOptimisticHolds) {
        state = next
        val iterator = timeoutJobs.entries.iterator()
        while (iterator.hasNext()) {
            val (token, job) = iterator.next()
            if (!next.containsToken(token)) {
                job.cancel()
                iterator.remove()
            }
        }
    }

    private fun startStatus(scope: StatusViewScope, action: HoldAction): Long? {
        if (currentWorkspaceKey.isEmpty()) return null
        val nowMs = maxOf(
            confirmedSnapshot?.statusView?.nowMs ?: 0L,
            StatusClock.now(),
        )
        val (next, token) = state.add(currentWorkspaceKey, action, confirmedSnapshot, scope, nowMs)
        updateState(next)
        return token
    }

    private fun startArchive(sessionId: String, archived: Boolean, sessions: List<CatalogSession>): Long? {
        if (currentWorkspaceKey.isEmpty()) return null
        val ids = archiveLifecycleIds(sessions, sessionId)
        val (next, token) = state.add(currentWorkspaceKey, HoldAction.Archive(sessionId, archived, ids), confirmedSnapshot)
        updateState(next)
        return token
    }

    private fun complete(token: Long, ok: Boolean) {
        if (!ok) {
            updateState(state.release(token))
            return
        }
        updateState(state.acknowledge(token, confirmedSnapshot, currentWorkspaceKey))
        if (state.containsToken(token)) {
            timeoutJobs.remove(token)?.cancel()
            timeoutJobs[token] = coroutineScope.launch {
                delay(HomeOptimisticHolds.HOLD_TIMEOUT_MS)
                updateState(state.release(token))
            }
        }
    }

    suspend fun runStatus(
        scope: StatusViewScope,
        command: StatusViewCommand,
        openedIds: Collection<String> = emptyList(),
        write: suspend () -> Int,
    ): Int {
        val token = HoldAction.fromCommand(command, openedIds)?.let { startStatus(scope, it) }
        var ok = false
        return try {
            write().also { ok = it > 0 }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            -1
        } finally {
            if (token != null) complete(token, ok)
        }
    }

    suspend fun runStatusUndo(
        scope: StatusViewScope,
        commands: List<StatusViewCommand>,
        write: suspend (StatusViewCommand) -> Int,
    ): Boolean {
        if (commands.isEmpty()) return true
        val paired = commands.map { it to HoldAction.fromCommand(it) }
        val bySession = paired.groupBy { (_, action) -> action?.sessionId.orEmpty() }
        val tokens = LinkedHashMap<String, Long>()
        for ((sessionId, entries) in bySession) {
            val stepActions = entries.mapNotNull { it.second }
            val combined = when (stepActions.size) {
                0 -> continue
                1 -> stepActions.single()
                else -> HoldAction.Sequence(sessionId, stepActions)
            }
            startStatus(scope, combined)?.let { tokens[sessionId] = it }
        }
        val remaining = tokens.toMutableMap()
        return try {
            var allOk = true
            for ((sessionId, entries) in bySession) {
                var sessionOk = true
                for ((command, _) in entries) {
                    // A command that changes nothing (0 writes) is no failure during Undo.
                    if (write(command) < 0) {
                        sessionOk = false
                        allOk = false
                    }
                }
                remaining.remove(sessionId)?.let { token -> complete(token, sessionOk) }
            }
            allOk
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        } finally {
            remaining.values.forEach { token -> complete(token, false) }
        }
    }

    suspend fun runArchive(
        sessionId: String,
        archived: Boolean,
        sessions: List<CatalogSession>,
        write: suspend () -> Unit,
    ): Boolean {
        val token = startArchive(sessionId, archived, sessions)
        var ok = false
        return try {
            write()
            ok = true
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        } finally {
            if (token != null) complete(token, ok)
        }
    }

    suspend fun runArchiveBatch(
        sessionIds: List<String>,
        archived: Boolean,
        sessions: List<CatalogSession>,
        writeOne: suspend (String) -> Boolean,
    ): Int {
        val tokens = sessionIds.associateWith { id -> startArchive(id, archived, sessions) }
        var failed = 0
        val completed = mutableSetOf<String>()
        try {
            for (id in sessionIds) {
                val ok = try {
                    writeOne(id)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                if (!ok) failed += 1
                completed += id
                tokens[id]?.let { complete(it, ok) }
            }
        } finally {
            for (id in sessionIds) {
                if (id !in completed) tokens[id]?.let { complete(it, false) }
            }
        }
        return failed
    }
}

internal suspend fun HomeOptimisticHoldController?.runStatus(
    scope: StatusViewScope,
    command: StatusViewCommand,
    openedIds: Collection<String> = emptyList(),
    write: suspend () -> Int,
): Int {
    if (this != null) return runStatus(scope, command, openedIds, write)
    return try {
        write()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        -1
    }
}

internal suspend fun HomeOptimisticHoldController?.runStatusUndo(
    scope: StatusViewScope,
    commands: List<StatusViewCommand>,
    write: suspend (StatusViewCommand) -> Int,
): Boolean {
    if (this != null) return runStatusUndo(scope, commands, write)
    return try {
        var allOk = true
        for (command in commands) {
            if (write(command) < 0) allOk = false
        }
        allOk
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }
}

internal suspend fun HomeOptimisticHoldController?.runArchive(
    sessionId: String,
    archived: Boolean,
    sessions: List<CatalogSession>,
    write: suspend () -> Unit,
): Boolean {
    if (this != null) return runArchive(sessionId, archived, sessions, write)
    return try {
        write()
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }
}

internal val LocalHomeOptimisticHolds = staticCompositionLocalOf<HomeOptimisticHoldController?> { null }

@Composable
internal fun rememberHeldCatalogSnapshot(
    userId: String?,
    workspaceId: String?,
    snapshot: CatalogSnapshot?,
): Pair<HomeOptimisticHoldController, CatalogSnapshot?> {
    val scope = rememberCoroutineScope()
    val key = workspaceHoldKey(userId, workspaceId)
    val controller = remember(scope) { HomeOptimisticHoldController(scope, key, snapshot) }
    SideEffect { controller.syncContext(key, snapshot) }
    LaunchedEffect(key, snapshot) { controller.reconcile(key, snapshot) }
    return controller to controller.apply(snapshot, key)
}

private fun confirmTier(
    sessionId: String,
    ids: Set<String>,
    tier: StatusTier,
    carriedInPinned: Boolean,
    sessionsById: Map<String, CatalogSession>,
    flat: Map<String, StatusViewRow>?,
    sessionMatches: (CatalogSession) -> Boolean,
    fallbackMatches: () -> Boolean,
    rowMatches: (StatusViewRow) -> Boolean = { true },
    tierMatches: (StatusViewRow) -> Boolean = { it.tier == tier },
): Boolean = when {
    carriedInPinned -> ids.all { id ->
        val s = sessionsById[id]
        s == null || s.archived || sessionMatches(s)
    }
    flat == null -> fallbackMatches()
    else -> {
        val matchesRow: (StatusViewRow) -> Boolean = { tierMatches(it) && rowMatches(it) }
        flat[sessionId]?.let(matchesRow) == true &&
            ids.all { id -> flat[id]?.let(matchesRow) ?: true }
    }
}

private fun flattenRows(rows: List<StatusViewRow>): List<StatusViewRow> =
    rows.flatMap { listOf(it) + flattenRows(it.children) }

private fun indexRows(layout: StatusViewLayout): Map<String, StatusViewRow> =
    flattenRows(layout.pinned.flatMap { it.rows } + layout.focus + layout.later + layout.settled)
        .associateBy { it.id }

/** The rows that go wherever [ids] go. */
private fun followersOf(layout: StatusViewLayout, ids: Set<String>): Set<String> {
    val rows = indexRows(layout)
    return ids.flatMap { id -> flattenRows(rows[id]?.children.orEmpty()) }.filter { it.followsParent }.mapTo(mutableSetOf()) { it.id }
}

private fun isNestedInPinned(layout: StatusViewLayout, id: String): Boolean =
    layout.pinned.any { group ->
        group.rows.any { root -> flattenRows(root.children).any { it.id == id } }
    }

private fun rowsInArea(layout: StatusViewLayout, target: StatusViewTarget): List<StatusViewRow> = when (target) {
    StatusViewTarget.Focus -> layout.focus
    is StatusViewTarget.Pinned -> layout.pinned.firstOrNull { it.sectionId == target.sectionId }?.rows.orEmpty()
}

private fun landed(layout: StatusViewLayout, command: StatusViewCommand.Move): Boolean {
    val ids = rowsInArea(layout, command.to).map { it.id }
    val pos = ids.indexOf(command.sessionId)
    if (pos < 0) return false
    return ids.getOrNull(pos + 1) == command.beforeId
}

private fun placement(layout: StatusViewLayout, sessionId: String): String {
    val areas = listOf("focus" to layout.focus, "later" to layout.later, "settled" to layout.settled) +
        layout.pinned.map { ("pinned:${it.sectionId.orEmpty()}") to it.rows }
    for ((name, rows) in areas) {
        val pos = rows.indexOfFirst { it.id == sessionId }
        if (pos >= 0) return "$name>${rows.getOrNull(pos + 1)?.id.orEmpty()}"
    }
    return ""
}

private data class ExtractOutcome(
    val layout: StatusViewLayout,
    val extracted: List<StatusViewRow>,
    val carriedFromPinned: List<StatusViewRow>,
)

private fun extractFromLayout(
    layout: StatusViewLayout,
    extractIds: Set<String>,
    sessionsById: Map<String, CatalogSession>,
    keepUnpinnedPinnedChildrenAsCarried: Boolean = false,
): ExtractOutcome {
    val extracted = mutableListOf<StatusViewRow>()
    val carriedFromPinned = mutableListOf<StatusViewRow>()
    val promotedToFocus = mutableListOf<StatusViewRow>()

    fun extractTier(rows: List<StatusViewRow>, tier: StatusTier, parentExtracted: Boolean = false, parentId: String? = null): List<StatusViewRow> = buildList {
        for (row in rows) {
            if (row.id in extractIds) {
                // A followed row taken out alone remembers the parent it can return to.
                extracted += row.copy(children = emptyList(), placeholderParentId = parentId?.takeIf { row.followsParent } ?: row.placeholderParentId)
                addAll(extractTier(row.children, tier, parentExtracted = true))
            } else if (parentExtracted && row.followsParent) {
                // Left by its parent: it places itself again, in Focus.
                promotedToFocus += row.copy(
                    tier = StatusTier.Focus, snoozedUntil = null, woken = false, followsParent = false,
                    children = extractTier(row.children, StatusTier.Focus, parentId = row.id),
                )
            } else {
                val keptChildren = extractTier(row.children, tier, parentId = row.id)
                add(
                    if (parentExtracted) {
                        row.copy(
                            tier = tier,
                            snoozedUntil = if (tier == StatusTier.Later) row.snoozedUntil else null,
                            woken = false,
                            children = keptChildren,
                        )
                    } else {
                        row.copy(tier = tier, children = keptChildren)
                    },
                )
            }
        }
    }

    fun releasePinnedChildren(
        children: List<StatusViewRow>,
        outRows: MutableList<StatusViewRow>,
        collectInto: MutableList<StatusViewRow>? = null,
    ) {
        for (child in children) {
            when {
                child.id in extractIds -> {
                    extracted += child.copy(children = emptyList())
                    releasePinnedChildren(child.children, outRows, collectInto)
                }
                sessionsById[child.id]?.pinned == true -> {
                    outRows += child.copy(tier = StatusTier.Pinned, followsParent = false, children = extractTier(child.children, StatusTier.Pinned, parentId = child.id))
                }
                else -> {
                    val kept = mutableListOf<StatusViewRow>()
                    releasePinnedChildren(child.children, outRows, kept)
                    val released = if (keepUnpinnedPinnedChildrenAsCarried) {
                        child.copy(children = kept)
                    } else {
                        child.copy(tier = StatusTier.Focus, snoozedUntil = null, woken = false, followsParent = false, children = kept)
                    }
                    when {
                        collectInto != null -> collectInto += released
                        keepUnpinnedPinnedChildrenAsCarried -> carriedFromPinned += released
                        else -> promotedToFocus += released
                    }
                }
            }
        }
    }

    val newPinned = layout.pinned.mapNotNull { group ->
        val outRows = mutableListOf<StatusViewRow>()
        for (row in group.rows) {
            if (row.id in extractIds) {
                extracted += row.copy(children = emptyList())
                releasePinnedChildren(row.children, outRows)
            } else {
                outRows += row.copy(children = extractTier(row.children, StatusTier.Pinned, parentId = row.id))
            }
        }
        if (group.sectionId == null && outRows.isEmpty() && group.hiddenCount == 0) null
        else group.copy(rows = outRows)
    }

    val newFocus = extractTier(layout.focus, StatusTier.Focus)
    val newLater = extractTier(layout.later, StatusTier.Later)
    val newSettled = extractTier(layout.settled, StatusTier.Settled)
    return ExtractOutcome(
        layout = layout.copy(
            pinned = newPinned,
            focus = promotedToFocus + newFocus,
            later = newLater,
            settled = newSettled,
        ),
        extracted = extracted,
        carriedFromPinned = carriedFromPinned,
    )
}

private fun moveTierRows(
    layout: StatusViewLayout,
    sessionId: String,
    ids: Set<String>,
    destTier: StatusTier,
    snoozedUntil: Long?,
    sessionsById: Map<String, CatalogSession>,
): StatusViewLayout {
    val settles = destTier == StatusTier.Settled
    val existing = indexRows(layout)[sessionId] ?: return layout
    if (destTier == StatusTier.Focus && existing.followsParent && existing.tier != StatusTier.Settled) return layout
    val outcome = extractFromLayout(layout, if (settles) ids else ids + followersOf(layout, ids), sessionsById)
    val root = outcome.extracted.firstOrNull { it.id == sessionId } ?: return layout
    if (destTier == StatusTier.Focus) returnToParent(outcome.layout, root, outcome.extracted)?.let { return it }
    val childRows = outcome.extracted.filter { it.id != sessionId }.map {
        it.copy(
            tier = destTier,
            snoozedUntil = snoozedUntil,
            woken = false,
            idle = if (destTier == StatusTier.Focus) it.idle else false,
            children = emptyList(),
            followsParent = !settles,
            placeholderParentId = null,
        )
    }
    val movedRoot = root.copy(
        tier = destTier,
        snoozedUntil = snoozedUntil,
        woken = false,
        idle = if (destTier == StatusTier.Focus) root.idle else false,
        children = childRows,
    )
    val base = outcome.layout
    return when (destTier) {
        StatusTier.Focus -> base.copy(focus = listOf(movedRoot) + base.focus)
        StatusTier.Later -> {
            val targetUntil = snoozedUntil ?: Long.MAX_VALUE
            val insertAt = base.later.indexOfFirst { (it.snoozedUntil ?: Long.MAX_VALUE) > targetUntil }
                .let { if (it < 0) base.later.size else it }
            val nextLater = base.later.toMutableList().apply { add(insertAt, movedRoot) }
            base.copy(later = nextLater)
        }
        StatusTier.Settled -> base.copy(settled = listOf(movedRoot) + base.settled)
        StatusTier.Pinned -> layout
    }
}

/** Nests a settled row its parent places, with the rows restored alongside it, back under that parent. */
private fun returnToParent(layout: StatusViewLayout, row: StatusViewRow, restored: List<StatusViewRow>): StatusViewLayout? {
    val parentId = row.placeholderParentId?.takeIf { row.followsParent } ?: return null
    var returned = false
    fun nest(rows: List<StatusViewRow>) = rows.map { parent ->
        if (parent.id != parentId) return@map parent
        returned = true
        parent.copy(children = parent.children + restored.map {
            it.copy(
                tier = parent.tier,
                snoozedUntil = if (parent.tier == StatusTier.Later) parent.snoozedUntil else null,
                woken = false,
                children = emptyList(),
                followsParent = true,
                placeholderParentId = null,
            )
        })
    }
    val next = layout.copy(
        pinned = layout.pinned.map { it.copy(rows = nest(it.rows)) },
        focus = nest(layout.focus),
        later = nest(layout.later),
    )
    return next.takeIf { returned }
}

private fun relocateRow(
    layout: StatusViewLayout,
    sessionId: String,
    to: StatusViewTarget,
    beforeId: String? = null,
    atFrontWhenNoBeforeId: Boolean = false,
    sessionsById: Map<String, CatalogSession>,
    parents: Map<String, String>,
): StatusViewLayout {
    val existing = indexRows(layout)[sessionId] ?: return layout
    val sameSection = when (to) {
        StatusViewTarget.Focus -> existing.tier == StatusTier.Focus
        is StatusViewTarget.Pinned -> layout.pinned.any { group ->
            group.sectionId == to.sectionId && group.rows.any { it.id == sessionId }
        }
    }
    // Only rows already in the destination can rejoin their parent.
    val destination = rowsInArea(layout, to)
    val joining = destination.filter { parents[it.id] == sessionId }
    val extractIds = setOf(sessionId) + followersOf(layout, setOf(sessionId)) + flattenRows(joining).map { it.id } +
        if (sameSection) flattenRows(existing.children).map { it.id } else emptyList()
    val outcome = extractFromLayout(layout, extractIds, sessionsById)
    val root = outcome.extracted.firstOrNull { it.id == sessionId } ?: return layout
    val destTier = when (to) {
        StatusViewTarget.Focus -> StatusTier.Focus
        is StatusViewTarget.Pinned -> StatusTier.Pinned
    }
    val rawChildren = outcome.extracted.filter { it.id != sessionId }
    val convertedChildren = flattenRows(rawChildren).map {
        it.copy(tier = destTier, snoozedUntil = null, woken = false, children = emptyList())
    }
    val movedRow = root.copy(
        tier = destTier,
        snoozedUntil = null,
        woken = false,
        children = convertedChildren,
    )
    return when (to) {
        StatusViewTarget.Focus -> {
            val focus = outcome.layout.focus.toMutableList()
            val pos = beforeId?.let { b -> focus.indexOfFirst { it.id == b } }?.takeIf { it >= 0 }
                ?: if (atFrontWhenNoBeforeId) 0 else focus.size
            focus.add(pos, movedRow)
            outcome.layout.copy(focus = focus)
        }
        is StatusViewTarget.Pinned -> insertIntoPinGroup(
            outcome.layout,
            sectionId = to.sectionId,
            beforeId = beforeId,
            row = movedRow,
            atFrontIfMissingOrNullBefore = atFrontWhenNoBeforeId,
        )
    }
}

private fun insertIntoPinGroup(
    layout: StatusViewLayout,
    sectionId: String?,
    beforeId: String?,
    row: StatusViewRow,
    atFrontIfMissingOrNullBefore: Boolean,
): StatusViewLayout {
    val pinned = layout.pinned.toMutableList()
    val index = pinned.indexOfFirst { it.sectionId == sectionId }
    if (index >= 0) {
        val group = pinned[index]
        val nextRows = group.rows.toMutableList()
        val insertAt = when {
            beforeId != null -> nextRows.indexOfFirst { it.id == beforeId }.takeIf { it >= 0 } ?: nextRows.size
            atFrontIfMissingOrNullBefore -> 0
            else -> nextRows.size
        }
        nextRows.add(insertAt, row)
        pinned[index] = group.copy(rows = nextRows)
    } else {
        val newGroup = StatusViewPinGroup(sectionId = sectionId, name = null, rows = listOf(row), hiddenCount = 0)
        if (sectionId == null) pinned.add(0, newGroup) else pinned.add(newGroup)
    }
    return layout.copy(pinned = pinned)
}
