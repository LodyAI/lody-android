package app.lody.android.today

import app.lody.android.auth.AccountController
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.runtime.RuntimeCommand
import app.lody.android.runtime.RuntimeEvent
import app.lody.android.runtime.RuntimeOwner
import app.lody.android.runtime.RuntimeResult
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.ScopedRuntimeEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Injectable I/O boundary for Today pages (mirrors iOS TodayService).
 * Production uses [RuntimeTodayService] backed by [RuntimeOwner] and [TodaySnapshotStore];
 * unit tests inject deterministic in-memory implementations.
 */
interface TodayService {
    val events: Flow<ScopedRuntimeEvent>
    val snapshotGeneration: Long
    fun isPlaintextWorkspace(workspaceId: String): Boolean
    suspend fun listDates(scope: RuntimeScope, userId: String): List<String>
    suspend fun openPage(scope: RuntimeScope, userId: String, date: String, cachedSnapshotBase64: String?): TodayPageModel
    suspend fun closePage(scope: RuntimeScope, userId: String, date: String)
    suspend fun closeAll(scope: RuntimeScope)
    suspend fun getSubtree(scope: RuntimeScope, userId: String, date: String, rootId: String): TodaySubtreeModel
    suspend fun runCommand(scope: RuntimeScope, userId: String, date: String, command: TodayCommandInput): TodayCommandOutcome
    suspend fun extract(scope: RuntimeScope, userId: String, date: String, ids: List<String>, includeAncestors: Boolean): TodayExtractOutput
    suspend fun appendSession(scope: RuntimeScope, userId: String, date: String, sessionId: String, cachedSnapshotBase64: String?): TodayAppendResult
    suspend fun readLocalSnapshot(scope: RuntimeScope, ownerUserId: String, date: String): String?
    suspend fun writeLocalSnapshot(scope: RuntimeScope, ownerUserId: String, date: String, snapshotBase64: String, generation: Long)
    suspend fun listLocalDates(scope: RuntimeScope, ownerUserId: String): List<String>
    /** A node's image on an open page as a local file path; downloads into the native cache on first use. */
    suspend fun resolveImage(scope: RuntimeScope, userId: String, date: String, nodeId: String): String =
        throw UnsupportedOperationException("Today images are not available")
}

internal class RuntimeTodayService(
    private val runtimeOwner: RuntimeOwner,
    private val account: AccountController,
    private val snapshots: TodaySnapshotStore,
) : TodayService {
    override val events: Flow<ScopedRuntimeEvent> get() = runtimeOwner.events
    override val snapshotGeneration: Long get() = snapshots.generation

    override fun isPlaintextWorkspace(workspaceId: String): Boolean =
        account.state.value.account?.workspaces?.firstOrNull { it.id == workspaceId }?.contentMode == WorkspaceContentMode.PLAINTEXT

    private fun requirePlaintext(scope: RuntimeScope) {
        account.requirePlaintext(scope)
    }

    override suspend fun listDates(scope: RuntimeScope, userId: String): List<String> {
        requirePlaintext(scope)
        return runtimeOwner.use(scope) {
            (it.execute(RuntimeCommand.TodayListDates(userId)) as RuntimeResult.TodayDates).dates
        }
    }

    override suspend fun openPage(
        scope: RuntimeScope,
        userId: String,
        date: String,
        cachedSnapshotBase64: String?,
    ): TodayPageModel {
        requirePlaintext(scope)
        return runtimeOwner.use(scope) {
            (it.execute(RuntimeCommand.TodayOpenPage(userId, date, cachedSnapshotBase64)) as RuntimeResult.TodayPage).value
        }
    }

    override suspend fun closePage(scope: RuntimeScope, userId: String, date: String) {
        runCatching {
            runtimeOwner.use(scope) { it.execute(RuntimeCommand.TodayClosePage(userId, date)) }
        }
    }

    override suspend fun closeAll(scope: RuntimeScope) {
        runCatching {
            runtimeOwner.use(scope) { it.execute(RuntimeCommand.TodayCloseAll) }
        }
    }

    override suspend fun getSubtree(
        scope: RuntimeScope,
        userId: String,
        date: String,
        rootId: String,
    ): TodaySubtreeModel {
        requirePlaintext(scope)
        return runtimeOwner.use(scope) {
            (it.execute(RuntimeCommand.TodayGetSubtree(userId, date, rootId)) as RuntimeResult.TodaySubtree).value
        }
    }

    override suspend fun runCommand(
        scope: RuntimeScope,
        userId: String,
        date: String,
        command: TodayCommandInput,
    ): TodayCommandOutcome {
        requirePlaintext(scope)
        return runtimeOwner.use(scope) {
            (it.execute(RuntimeCommand.TodayCommandCall(userId, date, command)) as RuntimeResult.TodayCommandOutcome).value
        }
    }

    override suspend fun extract(
        scope: RuntimeScope,
        userId: String,
        date: String,
        ids: List<String>,
        includeAncestors: Boolean,
    ): TodayExtractOutput {
        requirePlaintext(scope)
        return runtimeOwner.use(scope) {
            (it.execute(RuntimeCommand.TodayExtract(userId, date, ids, includeAncestors)) as RuntimeResult.TodayExtracted).value
        }
    }

    override suspend fun appendSession(
        scope: RuntimeScope,
        userId: String,
        date: String,
        sessionId: String,
        cachedSnapshotBase64: String?,
    ): TodayAppendResult {
        requirePlaintext(scope)
        return runtimeOwner.use(scope) {
            (it.execute(RuntimeCommand.TodayAppendSession(userId, date, sessionId, cachedSnapshotBase64)) as RuntimeResult.TodayAppended).value
        }
    }

    override suspend fun readLocalSnapshot(scope: RuntimeScope, ownerUserId: String, date: String): String? =
        if (isPlaintextWorkspace(scope.workspaceId)) snapshots.read(scope, ownerUserId, date) else null

    override suspend fun writeLocalSnapshot(
        scope: RuntimeScope,
        ownerUserId: String,
        date: String,
        snapshotBase64: String,
        generation: Long,
    ) {
        if (isPlaintextWorkspace(scope.workspaceId)) {
            snapshots.write(scope, ownerUserId, date, snapshotBase64, generation)
        }
    }

    override suspend fun listLocalDates(scope: RuntimeScope, ownerUserId: String): List<String> =
        if (isPlaintextWorkspace(scope.workspaceId)) snapshots.listDates(scope, ownerUserId) else emptyList()

    override suspend fun resolveImage(scope: RuntimeScope, userId: String, date: String, nodeId: String): String {
        requirePlaintext(scope)
        return runtimeOwner.use(scope) {
            (it.execute(RuntimeCommand.TodayResolveImage(userId, date, nodeId)) as RuntimeResult.TodayImageFile).path
        }
    }
}

/** Appends a session mention to the user's Today page for today and persists its local snapshot. */
suspend fun TodayService.appendSessionToLocalToday(
    scope: RuntimeScope,
    sessionId: String,
    todayDate: String = TodayDateHelper.localToday(),
): TodayAppendResult {
    val generation = snapshotGeneration
    val cached = readLocalSnapshot(scope, scope.accountId, todayDate)
    val result = appendSession(scope, scope.accountId, todayDate, sessionId, cached)
    result.snapshotBase64?.takeIf { it.isNotEmpty() }?.let { snapshot ->
        writeLocalSnapshot(scope, scope.accountId, todayDate, snapshot, generation)
    }
    return result
}
