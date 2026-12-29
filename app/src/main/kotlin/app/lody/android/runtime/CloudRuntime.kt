package app.lody.android.runtime

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Platform-neutral host contract. Calling coroutines may use any dispatcher. */
interface CloudRuntime {
    val scope: RuntimeScope
    val state: StateFlow<RuntimeStatus>
    val events: Flow<RuntimeEmission>
    suspend fun start()
    suspend fun setActive(active: Boolean)
    suspend fun execute(command: RuntimeCommand): RuntimeResult
    suspend fun stop()
}

/** Optional lifecycle & memory-pressure capability implemented by native Rust runtimes. */
internal interface SuspendableCloudRuntime {
    suspend fun suspendRuntime(drainTimeoutMs: Long = 4_000L)
    suspend fun resumeRuntime()
    suspend fun trimMemory(maxBytes: Long, maxRooms: Int)
    suspend fun lockE2ee(workspaceId: String? = null, reason: String)
}

data class RuntimeScope(val accountId: String, val workspaceId: String) {
    init { require(accountId.isNotBlank() && workspaceId.isNotBlank()); require(accountId.length <= 128 && workspaceId.length <= 128) }
}
/**
 * What an all-changes or file diff compares. [Branch] is the merge base against the working tree
 * (committed and uncommitted work) and is the machine default, so [wire] is null and it is not sent
 * to machines that predate the `scope` field; [Uncommitted] is HEAD against the working tree
 * (staged, unstaged and untracked work).
 */
enum class DiffScope(val wire: String?) {
    Branch(null),
    Uncommitted("uncommitted"),
}

sealed interface RuntimeCommand {
    data class ProviderDetail(val machineId: String, val id: String) : RuntimeCommand
    /** [readModelOptions] switches the agent through every model (Refresh models and modes). */
    data class ProviderProbe(val machineId: String, val id: String, val readModelOptions: Boolean = false) : RuntimeCommand
    data class ProviderOperation(val machineId: String, val id: String?, val action: String, val cliType: String? = null, val agentType: String? = null) : RuntimeCommand
    data class ProviderAuth(val request: ProviderAuthRequest) : RuntimeCommand
    data class AgentProviders(val action: ProviderAction) : RuntimeCommand
    /** Agent Roles settings: list, save (with the listed base) or delete; writes are never replayed. */
    data class AgentRoleSettings(val action: RoleSettingsAction) : RuntimeCommand
    /** Prompt shortcut settings: list, read one body, or save (never replayed). */
    data class ShortcutSettings(val action: ShortcutSettingsAction) : RuntimeCommand
    /** Workspace Machines settings: list, rename, offline remove or ping. */
    data class MachineSettings(val action: MachineSettingsAction) : RuntimeCommand
    /** GitLab instances on the user's own computers; every operation is sealed to that computer. */
    data class GitHosts(val action: GitHostsAction) : RuntimeCommand
    /** Per-project settings: worktree scripts, default MCP, history sync/import, local project removal. */
    data class ProjectSettings(val action: ProjectSettingsAction) : RuntimeCommand
    data class SetTabClosed(val id: String, val closed: Boolean) : RuntimeCommand
    /** Stops or resumes collaboration across a conversation tree (web `setTreeCollaborationStopped`); a write, never replayed. */
    data class SetCollaborationStopped(val id: String, val stopped: Boolean) : RuntimeCommand
    /** The user's unlink record for one linked PR URL (web `unlinkSessionPullRequestFromUi`); a write, never replayed. */
    data class UnlinkPullRequest(val id: String, val url: String) : RuntimeCommand
    /** Archives or unarchives a conversation (upstream `archiveSession`); a write, never replayed. */
    data class ArchiveSession(val id: String, val archived: Boolean) : RuntimeCommand
    /** Renames a conversation (upstream `renameSession`, iOS `SessionWrite.rename`); a write, never replayed. */
    data class RenameSession(val id: String, val title: String) : RuntimeCommand
    /** Generates a candidate title draft from recent conversation history (upstream `generateSessionTitle`). Read-only against SessionMeta. */
    data class GenerateSessionTitle(val id: String) : RuntimeCommand
    /** Changes the conversation owner (upstream `setSessionOwner`, web Change owner); a write, never replayed. */
    data class SetSessionOwner(val id: String, val userId: String) : RuntimeCommand
    /** Deletes a conversation and its contained Tabs (upstream `deleteSession`); a write, never replayed. */
    data class DeleteSession(val id: String, val ids: List<String>) : RuntimeCommand
    /** The conversation's working directory on its computer (upstream `sessionWorkspacePath`). Read only. */
    data class SessionWorkspacePath(val id: String) : RuntimeCommand
    /** The transcript as Markdown (upstream `conversationMarkdown`). Read only. */
    data class ConversationMarkdown(
        val sessionId: String,
        val participants: Map<String, String>,
        val incompleteNotice: String,
        val throughMessageId: String? = null,
    ) : RuntimeCommand
    /**
     * One Status view or pin-section change (runtime `statusViewCommand`): the runtime plans it
     * against its replica with the shared planner and writes. [scope] is the list the gesture
     * happened in (`move.beforeId` resolves against it). A write, never replayed.
     */
    data class StatusView(val command: StatusViewCommand, val scope: StatusViewScope? = null) : RuntimeCommand
    /** The four Later presets resolved on the runtime's synced clock (`snoozePresets`). Read only. */
    data object SnoozePresets : RuntimeCommand
    /** Records that the conversation was read up to [lastReadAt] and/or acknowledged [seenFailedUserMsgId] (upstream `markSessionRead`). */
    data class MarkRead(val id: String, val lastReadAt: Long? = null, val seenFailedUserMsgId: String? = null) : RuntimeCommand
    /** Marks a conversation unread (upstream `markSessionUnread`). */
    data class MarkUnread(val id: String) : RuntimeCommand
    /** Lists registered Today dates (`YYYY-MM-DD`, newest first) for [userId]. */
    data class TodayListDates(val userId: String) : RuntimeCommand
    /** Opens and syncs one Today page, optionally hydrated with [cachedSnapshotBase64]. */
    data class TodayOpenPage(val userId: String, val date: String, val cachedSnapshotBase64: String? = null) : RuntimeCommand
    /** Closes one open Today page subscription. */
    data class TodayClosePage(val userId: String, val date: String) : RuntimeCommand
    /** Closes all open Today pages. */
    data object TodayCloseAll : RuntimeCommand
    /** Reads a zoomed node's subtree and breadcrumbs. */
    data class TodayGetSubtree(val userId: String, val date: String, val rootId: String) : RuntimeCommand
    /** Runs one Today outline/text/undo command on an open page. */
    data class TodayCommandCall(val userId: String, val date: String, val command: app.lody.android.today.TodayCommandInput) : RuntimeCommand
    /** Extracts fragments and Markdown (with optional ancestor context) for [ids]. */
    data class TodayExtract(val userId: String, val date: String, val ids: List<String>, val includeAncestors: Boolean = false) : RuntimeCommand
    /** Appends a session mention node to [date] for [userId]. */
    data class TodayAppendSession(val userId: String, val date: String, val sessionId: String, val cachedSnapshotBase64: String? = null) : RuntimeCommand
    /** Resolves a node's Today image to a local file, downloading it into the native cache on first use (Rust runtime only). */
    data class TodayResolveImage(val userId: String, val date: String, val nodeId: String) : RuntimeCommand
    /** [billing]: a Tab is a session, so the free-plan session quota applies (null fails open). */
    data class CreateTab(val parentId: String, val id: String, val title: String, val billing: org.json.JSONObject? = null) : RuntimeCommand
    /** [includeOffline]: schedule targets, every readable computer's agents; new chats keep online agents. */
    data class GetCreationOptions(val projectId: String?, val agentConfigId: String? = null, val includeOffline: Boolean = false) : RuntimeCommand
    /** The workspace's Agent Roles readable by this user. Read only. */
    data object ListAgentRoles : RuntimeCommand
    /** The workspace's MCP servers and per-project default selections (upstream `mcpCatalog`). Read only. */
    data object ListMcpCatalog : RuntimeCommand
    /** A session alone, whose first turn the outbox sends as an ordinary [SendText] (iOS `createSession`). */
    data class CreateSession(val request: CreateRequest, val billing: org.json.JSONObject? = null) : RuntimeCommand
    data class SendText(val request: SendTextRequest, val billing: org.json.JSONObject? = null) : RuntimeCommand
    /** The workspace's plan tier (`free` / `plus` / `enterprise`); null when unknown. Read only. */
    data object WorkspacePlan : RuntimeCommand
    /** Turn-send billing admission (upstream `checkTurnQuota`), before attachments upload; answers [RuntimeResult.Sent]. Read only. */
    data class TurnQuota(val sessionId: String, val billing: org.json.JSONObject? = null) : RuntimeCommand
    data class WatchSession(val id: String, val historyStart: Int? = null, val historyAnchorId: String? = null) : RuntimeCommand
    data class EnsureSession(val id: String) : RuntimeCommand
    data class ReleaseReserve(val id: String) : RuntimeCommand
    data class LoadOlderSession(val id: String) : RuntimeCommand
    data class RetryPendingInput(
        val sessionId: String,
        val inputId: String,
        val ownedRequest: String? = null,
        val ownedRevision: String? = null,
        val steerTarget: String? = null,
        val source: QueueSource? = null,
        val readOnly: Boolean = false,
        val background: Boolean = false,
        /** Locally gate inspection even before an enqueue has returned a revision. */
        val pendingOffer: Boolean = false,
        val repairDispatch: Boolean = false,
    ) : RuntimeCommand
    data class ForgetPendingInput(val sessionId: String, val inputId: String) : RuntimeCommand
    data class CloseSession(val id: String) : RuntimeCommand
    /** One step's detail from the watched session (command, output, diff). Read only. */
    data class ItemDetail(val sessionId: String, val entryId: String, val itemId: String) : RuntimeCommand
    /** One changed file's diff for one turn, from the session's computer. Read only. */
    data class TurnDiff(
        val sessionId: String,
        val entryId: String,
        val path: String,
        val cursor: String? = null,
    ) : RuntimeCommand
    /** Every file the working tree changed, from the session's computer (upstream `workspaceChanges`). Read only. */
    data class WorkspaceChanges(
        val sessionId: String,
        val scope: DiffScope? = null,
        val cursor: String? = null,
        val limit: Int? = null,
    ) : RuntimeCommand
    /** One changed file's current diff against its base (upstream `fileDiff`). Read only. */
    data class FileDiff(
        val sessionId: String,
        val path: String,
        val scope: DiffScope? = null,
        val cursor: String? = null,
    ) : RuntimeCommand
    /**
     * One folder of the session's local project ([relativePath] from the project root, "" for the
     * root), from the session's computer (upstream `listDir`). Read only.
     */
    data class ListDir(
        val sessionId: String,
        val relativePath: String,
        val cursor: String? = null,
        val limit: Int? = null,
    ) : RuntimeCommand
    /** One file's contents (upstream `readFile`, at most 5 MiB), from the session's computer. Read only. */
    data class ReadFile(val sessionId: String, val path: String) : RuntimeCommand
    /** One 512 KiB range of a computer file (upstream `readFileChunk`, up to 100 MiB on paid plans). Read only. */
    data class ReadFileChunk(
        val sessionId: String,
        val path: String,
        val offset: Long,
        val revision: String? = null,
    ) : RuntimeCommand
    /** Shareable turns and caption metadata from the watched session (`conversationShareMessages`). Read only. */
    data class ConversationShareMessages(val sessionId: String) : RuntimeCommand
    /** One mention category for the composer's @ panel (upstream `mentionCatalog`). Read only. */
    data class MentionCatalog(val category: String, val source: MentionSource) : RuntimeCommand
    /**
     * Add a local folder as a project (upstream `localProjects`): `machines`, `roots`, `browse`,
     * `createDirectory`, `add` (writes, never retried) or `cancel`, for one folder browser ([browserId]).
     */
    sealed interface LocalProjectsAction {
        data object Machines : LocalProjectsAction
        data class Roots(val machineId: String) : LocalProjectsAction
        data class Browse(val machineId: String, val path: String? = null, val cursor: String? = null) : LocalProjectsAction
        data class CreateDirectory(val machineId: String, val parentPath: String, val name: String) : LocalProjectsAction
        data class Add(val machineId: String, val path: String) : LocalProjectsAction
        data object Cancel : LocalProjectsAction
    }

    data class LocalProjects(val browserId: String, val action: LocalProjectsAction) : RuntimeCommand
    /**
     * One page of a local project's Git branches for the new-chat worktree picker
     * (`local-project/list-branches` on [machineId]); old selectors and the next cursor are opaque.
     * Read only.
     */
    data class LocalProjectBranches(val machineId: String, val localProjectId: String, val cursor: String? = null) : RuntimeCommand
    /** The workspace's multi-repository projects (upstream `projectGroups`). Read only. */
    data object ListProjectGroups : RuntimeCommand
    /** A prompt shortcut's body ({prompt, mentions}) by id, for the composer. Read only. */
    data class ShortcutBody(val id: String) : RuntimeCommand
    /** Stops the watched session's running turn (upstream `controlTurn`). A write, never retried. */
    data class StopTurn(val sessionId: String, val machineId: String, val turnId: String) : RuntimeCommand
    /** Steers the running turn with a queued item (upstream `controlTurn` action=`steer`). */
    data class SteerTurn(
        val sessionId: String,
        val machineId: String,
        val turnId: String,
        val messageId: String,
        val interrupt: Boolean = false,
        val source: QueueSource? = null,
    ) : RuntimeCommand
    /** Queue mutations on the watched session (remove, reorder, lock, unlock, save, send). */
    data class ManageMessageQueue(val payload: org.json.JSONObject) : RuntimeCommand
    data class MessageAction(val kind: String, val payload: org.json.JSONObject, val billing: org.json.JSONObject? = null) : RuntimeCommand
    /** Checks or executes a native session fork (`forkSession`). `targetSessionId == null` reads eligibility; non-null sends once. */
    data class ForkSession(
        val sourceSessionId: String,
        val sourceTurnId: String,
        val targetSessionId: String? = null,
        val destination: ForkDestination = ForkDestination.Shared,
        val acknowledgeDirtySource: Boolean = false,
    ) : RuntimeCommand
    /** The workspace's schedules and the zones their rules are authored in. Read only. */
    data object ListSchedules : RuntimeCommand
    /** One schedule with its prompt, model, mode and project. Read only. */
    data class ScheduleDetail(val scheduleId: String) : RuntimeCommand
    /** An owner write (create / edit / pause / resume / run / delete); never retried here. */
    data class ScheduleCommand(val request: ScheduleCommandRequest) : RuntimeCommand
    /** Live-status check for a schedule's bound chat before manual Run now. Read only. */
    data class SessionLiveStatus(val sessionId: String, val machineId: String? = null) : RuntimeCommand
    /** The watched session's managed web preview: create (or reuse), check status, or revoke. Never retried. */
    data class SessionPreview(
        val sessionId: String,
        val action: BrowserPreviewAction = BrowserPreviewAction.CREATE,
        val restart: Boolean = false,
        val stopProcess: Boolean = false,
    ) : RuntimeCommand
    /** One iOS Simulator / Android Emulator lifecycle call for the session (list / start / status / stop). */
    data class DeviceControl(val platform: DevicePlatform, val sessionId: String, val command: DeviceCommand) : RuntimeCommand
    /** Remote automation control for a plaintext session (list / settings / configure / cancel). */
    data class SessionAutomation(val sessionId: String, val command: SessionAutomationCommand) : RuntimeCommand
    /**
     * Save / create ([accept]) or dismiss an Agent's proposal in the watched session (upstream
     * `decideProposal`); the outcome is recorded in history. A write, never retried here.
     */
    data class DecideProposal(val sessionId: String, val entryId: String, val itemId: String, val accept: Boolean) : RuntimeCommand
    /** Reads what an undecided edit proposal would change in the live schedule (upstream `inspectProposal`); a read. */
    data class InspectProposal(val sessionId: String, val entryId: String, val itemId: String) : RuntimeCommand
    /**
     * Answers a permission request (a plan approval) in the watched session with one of its
     * options (upstream `respondPermission`); answers [RuntimeResult.PermissionAnswered]. A write,
     * never retried here.
     */
    data class RespondPermission(
        val sessionId: String, val entryId: String, val itemId: String, val requestId: String, val optionId: String,
        /** An ask-user-question's answers by [QuestionMeta.key]: a label or text, or a multi-select's labels. */
        val answers: Map<String, Any>? = null,
    ) : RuntimeCommand
    data object Ping : RuntimeCommand
    data object InspectSchema : RuntimeCommand
}
sealed interface RuntimeResult {
    data class ProviderDetail(val value: app.lody.android.runtime.ProviderDetail) : RuntimeResult
    data class ProviderProbe(val value: app.lody.android.runtime.ProviderProbe) : RuntimeResult
    data class ProviderOperation(val value: app.lody.android.runtime.ProviderOperation) : RuntimeResult
    data class ProviderAuth(val value: ProviderAuthState) : RuntimeResult
    data class AgentProviders(val value: app.lody.android.runtime.AgentProviders) : RuntimeResult
    data class RoleSettings(val value: RoleSettingsSnapshot) : RuntimeResult
    data class ShortcutSettings(val value: ShortcutSettingsResult) : RuntimeResult
    data class MachineSettings(val value: MachineRuntimeResult) : RuntimeResult
    data class GitHosts(val value: GitHostsOutcome) : RuntimeResult
    data class ProjectSettings(val value: ProjectSettingsOutcome) : RuntimeResult
    data class MessageAction(val value: org.json.JSONObject) : RuntimeResult
    data class ForkSession(val value: ForkSessionResult) : RuntimeResult
    data class Options(val value: CreationOptions) : RuntimeResult
    data class Roles(val value: List<AgentRole>) : RuntimeResult
    data class McpCatalog(val value: app.lody.android.runtime.McpCatalog) : RuntimeResult
    data class Mentions(val value: MentionCatalogPage) : RuntimeResult
    /** The `localProjects` outcome as the runtime sent it (`machines`, `directory`, `project`, …). */
    data class LocalProjects(val value: org.json.JSONObject) : RuntimeResult
    /** One page of a local project's branch selectors (`git`, `names`, `pinned`, `current`, `defaultBranch`, `nextCursor`). */
    data class LocalProjectBranches(val value: org.json.JSONObject) : RuntimeResult
    data class Shortcut(val value: org.json.JSONObject) : RuntimeResult
    data class ProjectGroups(val value: List<ProjectGroup>) : RuntimeResult
    data class Schedules(val value: ScheduleList) : RuntimeResult
    data class Schedule(val value: app.lody.android.runtime.ScheduleDetail) : RuntimeResult
    /** The schedule a command wrote. */
    data class ScheduleWritten(val scheduleId: String) : RuntimeResult
    data class SessionLiveStatus(val value: app.lody.android.runtime.SessionLiveStatus) : RuntimeResult
    /** A proposal's recorded outcome (`saved` / `created` / `applied` / `dismissed`). */
    data class ProposalDecided(val outcome: String, val scheduleId: String? = null) : RuntimeResult
    data class ProposalInspected(val value: ProposalInspection) : RuntimeResult
    /** A permission answer's state: `accepted`, `stale` (the request is gone) or `conflict` (answered elsewhere). */
    data class PermissionAnswered(val state: String) : RuntimeResult
    data class Created(val value: CreationReceipt) : RuntimeResult
    data class Plan(val tier: String?) : RuntimeResult
    /** Upstream send state (`sent` / `queued` / `not_sent` / `unknown`); a machine ACK is delivery only. */
    data class Sent(
        val state: String,
        val reason: String? = null,
        val rpcAccepted: Boolean? = null,
        val ownedRequest: String? = null,
        val revisionId: String? = null,
        val awaitingGuide: Boolean = false,
    ) : RuntimeResult
    data class TurnControlled(val state: String, val reason: String? = null) : RuntimeResult
    data class QueueManaged(val state: String, val reason: String? = null, val revisionId: String? = null) : RuntimeResult
    /** Authoritative pending-input reconciliation outcome (`pending` / `accepted` / `queued` / `settled` / `not_saved` / `terminal`). */
    data class PendingInputRetried(val state: String, val revisionId: String? = null) : RuntimeResult
    data object Accepted : RuntimeResult
    data class GeneratedTitle(val value: GeneratedSessionTitleResult) : RuntimeResult
    data class SnoozePresets(val value: List<SnoozePreset>) : RuntimeResult
    /** Session metadata patches and pin-section rows a Status view command wrote; 0 is refused or a no-op. */
    data class StatusViewWrites(val writes: Int) : RuntimeResult
    data class Detail(val value: StepDetail) : RuntimeResult
    data class Diff(val value: FileDiff) : RuntimeResult
    data class WorkspaceChanges(val value: app.lody.android.runtime.WorkspaceChanges) : RuntimeResult
    data class Directory(val value: DirectoryListing) : RuntimeResult
    data class File(val value: FileContent) : RuntimeResult
    data class FileChunkResult(val value: FileChunk) : RuntimeResult
    data class ConversationShare(val value: ConversationShareData) : RuntimeResult
    /** The session ids a `deleteSession` write removed. */
    data class Deleted(val ids: List<String>) : RuntimeResult
    /** A conversation's working directory; null when the runtime cannot resolve it. */
    data class WorkspacePath(val path: String?) : RuntimeResult
    /** The transcript's Markdown, or its omission summary. */
    data class ConversationMarkdown(val value: ConversationMarkdownResult) : RuntimeResult
    data class TodayDates(val dates: List<String>) : RuntimeResult
    data class TodayPage(val value: app.lody.android.today.TodayPageModel) : RuntimeResult
    data class TodaySubtree(val value: app.lody.android.today.TodaySubtreeModel) : RuntimeResult
    data class TodayCommandOutcome(val value: app.lody.android.today.TodayCommandOutcome) : RuntimeResult
    data class TodayExtracted(val value: app.lody.android.today.TodayExtractOutput) : RuntimeResult
    data class TodayAppended(val value: app.lody.android.today.TodayAppendResult) : RuntimeResult
    data class TodayImageFile(val path: String) : RuntimeResult
    data class Pong(val healthy: Boolean) : RuntimeResult
    data class Preview(val value: BrowserPreviewReply) : RuntimeResult
    data class Device(val value: DeviceControlReply) : RuntimeResult
    data class Automation(val value: SessionAutomationReply) : RuntimeResult
    data class Schema(val machineIds: Set<String>, val creationTrials: Map<String, String>) : RuntimeResult
}
enum class RuntimeErrorCategory(val readRetryable: Boolean) {
    AUTH(false),
    NETWORK(true),
    PROTOCOL(false),
    RUNTIME(true),
    BUSINESS(false),
    CANCELLED(false),
    UNSUPPORTED(false),
}

data class RuntimeFault(val code: String, val category: RuntimeErrorCategory) {
    /**
     * Whether a read-only runtime command that failed with this fault may auto-retry or re-arm on
     * foreground return. Lifecycle interruptions (`runtime_suspended`, `runtime_replaced`,
     * `runtime_stopped`) stay re-armable; `scope_changed` and permanent permission/not-found/protocol
     * failures do not.
     */
    val readRetryable: Boolean
        get() {
            val normalized = code.trim().lowercase()
            if (normalized in LIFECYCLE_RETRYABLE_CODES) return true
            if (!category.readRetryable) return false
            val detail = normalized.removePrefix("runtime_command_failed:")
            return detail !in PERMANENT_READ_CODES
        }

    private companion object {
        val LIFECYCLE_RETRYABLE_CODES = setOf("runtime_suspended", "runtime_replaced", "runtime_stopped")
        val PERMANENT_READ_CODES = setOf(
            "permission_denied",
            "unauthorized",
            "forbidden",
            "session_archived",
            "not_found",
            "session_not_found",
            "unsupported_protocol",
            "stale",
            "context_mismatch",
            "handle_expired",
            "invalid_cursor",
            "cursor_expired",
            "budget_too_small",
            "session_limit",
            "session_too_large",
        )
    }
}

/** Structured failure code returned by `generateSessionTitle`. */
enum class GenerateSessionTitleErrorCode(val wire: String) {
    EmptyHistory("empty_history"),
    SessionArchived("session_archived"),
    SessionNotFound("session_not_found"),
    MachineAccessDenied("machine_access_denied"),
    ProviderUnavailable("provider_unavailable"),
    GenerationFailed("generation_failed"),
    Timeout("timeout"),
    Cancelled("cancelled"),
    Unsupported("unsupported"),
    InternalError("internal_error"),
    ;

    companion object {
        fun fromWire(raw: String): GenerateSessionTitleErrorCode =
            entries.firstOrNull { it.wire == raw } ?: GenerationFailed
    }
}

/** Outcome of `generateSessionTitle`: either a draft candidate title or a structured failure code. */
sealed interface GeneratedSessionTitleResult {
    data class Ready(val title: String) : GeneratedSessionTitleResult
    data class Failed(val code: GenerateSessionTitleErrorCode, val message: String? = null) : GeneratedSessionTitleResult
}
/** Target placement for a native session fork (`forkSession`). */
enum class ForkDestination(val wire: String) {
    Shared("shared"),
    NewWorktree("new_worktree"),
}

/** Structured confirmation reason returned by `forkSession` before creating a new worktree. */
enum class ForkConfirmationReason(val wire: String) {
    SourceWorktreeDirty("source_worktree_dirty"),
    ;

    companion object {
        fun fromWire(raw: String?): ForkConfirmationReason? =
            entries.firstOrNull { it.wire == raw }
    }
}

/** Structured rejection reason returned by `forkSession`. */
enum class ForkRejectReason(val wire: String) {
    UnsupportedProvider("unsupported_provider"),
    Archived("archived"),
    ReadOnly("read_only"),
    TurnUnavailable("turn_unavailable"),
    NotReady("not_ready"),
    WorktreeUnavailable("worktree_unavailable"),
    WorktreeFailed("worktree_failed"),
    ;

    companion object {
        fun fromWire(raw: String?): ForkRejectReason =
            entries.firstOrNull { it.wire == raw } ?: TurnUnavailable
    }
}

/** Outcome of `forkSession` read or send. */
sealed interface ForkSessionResult {
    data class Ready(val worktreeAvailable: Boolean = false) : ForkSessionResult
    data object Created : ForkSessionResult
    data class ConfirmationRequired(val reason: ForkConfirmationReason) : ForkSessionResult
    data class Rejected(val reason: ForkRejectReason) : ForkSessionResult
    data object Unknown : ForkSessionResult
}
class RuntimeException(val fault: RuntimeFault, cause: Throwable? = null) : Exception(fault.code, cause), RetryableReadFailure {
    override val readRetryable: Boolean get() = fault.readRetryable
}

/** Normalized remote repository coordinates from catalog project metadata (GitHub or GitLab). */
data class CatalogRemoteRepo(val provider: String, val baseUrl: String, val repoPath: String)

/** [repositories]: a multi-repository project's GitHub members (`projectRun`), in member order. */
data class CatalogProject(
    val id: String,
    val machineId: String,
    val name: String,
    val rootPath: String,
    val repoFullName: String? = null,
    val repositories: List<String> = emptyList(),
    val remoteRepo: CatalogRemoteRepo? = null,
)
/** [ci] is the web CI verdict code, [merge] GitHub's merge state (`c` clean, `d` conflicts, …); [url] opens it. */
data class CatalogPullRequest(
    val repository: String, val number: Int, val status: String, val ci: String? = null,
    val url: String? = null, val merge: String? = null,
    val provider: String? = null, val baseUrl: String? = null,
) {
    /**
     * Web `resolveSessionPullRequestDisplayStatus`: `queued` while an open PR waits in GitHub's
     * merge queue (`merge == "q"`); merged, closed and draft always win over a stale `q`, and any
     * other merge state leaves [status] as it is.
     */
    val displayStatus: String get() = if (status == "open" && merge == "q") "queued" else status

    val isGitLab: Boolean
        get() = provider == "gitlab" || (url?.contains("/-/merge_requests/") == true)

    val resolvedUrl: String
        get() {
            val explicit = url?.trim().orEmpty()
            if (explicit.isNotEmpty()) return explicit
            if (isGitLab) {
                val base = baseUrl?.trim()?.trimEnd('/').takeUnless { it.isNullOrEmpty() } ?: "https://gitlab.com"
                return "$base/$repository/-/merge_requests/$number"
            }
            return "https://github.com/$repository/pull/$number"
        }
}
/**
 * A PR link the computer has not associated yet (web `SessionPullRequestLinkListItem` pending):
 * [reason] `checking` until GitHub confirms it, `unreadable` when the computer's GitHub account
 * could not read it, `unsupported` for a provider Lody does not read. iOS: `SessionPullRequestLink`.
 */
data class CatalogPullRequestLink(val url: String, val repository: String? = null, val number: Int? = null, val reason: String)
/** Lifecycle state of Auto delivery for a conversation's pull request (`SessionMeta.autoDelivery.state`). */
enum class AutoDeliveryState(val wire: String) {
    Pr("pr"),
    Ci("ci"),
    Fix("fix"),
    Conflict("conflict"),
    Merge("merge"),
    Ready("ready"),
    Merged("merged"),
    Stalled("stalled");

    val isStalled: Boolean get() = this == Stalled
    val isMerged: Boolean get() = this == Merged
    val isActiveWork: Boolean get() = this == Fix || this == Conflict || this == Merge

    companion object {
        fun fromWire(value: String?): AutoDeliveryState? = entries.firstOrNull { it.wire == value }
    }
}

/** Merge strategy option for Auto delivery (`autoDeliver.mergeMethod`). */
enum class AutoDeliverMergeMethod(val wire: String) {
    Auto("auto"),
    Squash("squash"),
    Merge("merge"),
    Rebase("rebase");

    companion object {
        fun fromWire(value: String?): AutoDeliverMergeMethod = entries.firstOrNull { it.wire == value } ?: Auto
    }
}

/** Auto delivery progress written by the owning machine (`SessionMeta.autoDelivery`). */
data class CatalogAutoDelivery(
    val state: AutoDeliveryState,
    val attempt: Int? = null,
    val reason: String? = null,
    val blockReason: String? = null,
    val prUrl: String? = null,
    val prIndex: Int? = null,
    val prTotal: Int? = null,
    val updatedAt: Long = 0L,
) {
    val isStoppedNudge: Boolean get() = state == AutoDeliveryState.Stalled && reason == "stopped"
}

data class AutomationCompactWhenIdle(
    val contextTokens: Int = 300_000,
    val cacheTtlMs: Int = 600_000,
    val leadTimeMs: Int = 60_000,
)

data class AutomationAutoDeliverOptions(
    val fixCi: Boolean = true,
    val resolveConflicts: Boolean = true,
    val merge: Boolean = true,
    val mergeMethod: AutoDeliverMergeMethod = AutoDeliverMergeMethod.Auto,
    val prUrls: List<String>? = null,
)

data class AutomationSettings(
    val recoverCapacity: Boolean? = null,
    val archiveAfterMerge: Boolean? = null,
    val compactWhenIdleEnabled: Boolean? = null,
    val compactWhenIdle: AutomationCompactWhenIdle? = null,
    val autoDeliverEnabled: Boolean? = null,
    val autoDeliver: AutomationAutoDeliverOptions? = null,
)

data class AutomationWaitContinuation(
    val state: String,
    val reason: String? = null,
)

data class AutomationWait(
    val id: String,
    val sessionId: String,
    val reason: String? = null,
    val state: String,
    val nextCheckAt: Long,
    val expiresAt: Long? = null,
    val lastError: String? = null,
    val continuation: AutomationWaitContinuation? = null,
) {
    val isPollingActive: Boolean get() = state == "waiting" || state == "checking"
}

sealed interface SessionAutomationCommand {
    data object ListWaits : SessionAutomationCommand
    data object GetSettings : SessionAutomationCommand
    data class Configure(val settings: AutomationSettings) : SessionAutomationCommand
    data class Cancel(val id: String) : SessionAutomationCommand
}

data class SessionAutomationReply(
    val ok: Boolean,
    val waits: List<AutomationWait>? = null,
    val settings: AutomationSettings? = null,
    val error: String? = null,
    val status: Int? = null,
)

/** Slim Workspace Meta link (`SessionMeta.bot`) binding a session to its first-class Bot. */
data class SessionBotMarker(
    val version: Int = 1,
    val botId: String? = null,
    /** Execution role: null/"chat", "trigger", "collab_request", or "channel". */
    val contextKind: String? = null,
    val contextKey: String? = null,
    val pendingDecisionAt: Long? = null,
    val pendingDecisionTitle: String? = null,
) {
    val isBackgroundContext: Boolean
        get() = contextKind != null && contextKind != "chat"
}

/** First-class Bot entity from Workspace Flock (`['bot', botId]`). */
data class WorkspaceBot(
    val id: String,
    /** `"primary"` or `"specialist"`. */
    val kind: String,
    val ownerUserId: String,
    /** `"private"` or `"workspace"`. */
    val visibility: String,
    val name: String,
    val description: String? = null,
    val avatarRev: String? = null,
    val activeSessionId: String,
    val machineId: String,
    val agentConfigId: String? = null,
    val isArchived: Boolean = false,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val revision: Int = 1,
) {
    val isPrimary: Boolean get() = kind == "primary"
    val isSpecialist: Boolean get() = kind == "specialist"
    val isShared: Boolean get() = visibility == "workspace"
}

/** Required identity / state fields first; the rest are optional display fields (times in epoch ms). */
data class CatalogSession(
    val id: String, val machineId: String, val projectId: String, val title: String, val status: String, val archived: Boolean, val pinned: Boolean, val createdAt: String,
    val branchName: String? = null, val baseBranch: String? = null, val lastMessageAt: Long? = null, val lastReadAt: Long? = null, val awaitingUserSince: Long? = null,
    /** Status view metadata (display only; the runtime's layout decides tiers and order). */
    val orderKey: String? = null, val pinSectionId: String? = null, val snoozedUntil: Long? = null, val settledAt: Long? = null, val focusRestoredAt: Long? = null,
    val pullRequests: List<CatalogPullRequest> = emptyList(),
    /** Linked PRs not yet associated, in link order (runtime `pullRequestLinks`). */
    val pullRequestLinks: List<CatalogPullRequestLink> = emptyList(),
    /** The owning Lody user (session meta `userId`); null from caches written before the field. */
    val userId: String? = null,
    /** Opened-by relations (Home nests a chat under the one that opened it) and Tab containment. */
    val openedBySessionId: String? = null,
    val openedByBotId: String? = null,
    val openedByRootSessionId: String? = null,
    val parentSessionId: String? = null,
    val childSessionPlacement: String? = null,
    /** Bot conversation marker (`SessionMeta.bot`), present on Bot-owned conversations. */
    val bot: SessionBotMarker? = null,
    /** The assistant the session runs, needed to send a turn. */
    val cliType: String? = null,
    val agentType: String? = null,
    val resume: String? = null,
    /** The session's own Agent Config (ACP provider); its Roles bind to it. */
    val agentConfigId: String? = null,
    /** Agent Role provenance written on session creation (`SessionMeta.agentRoleId`). */
    val agentRoleId: String? = null,
    /** The last model's display name, for the agent's header. */
    val modelName: String? = null,
    /** Working tree vs base (`diffStats.allChange`) and git publish state, for the action bar. */
    val diffAdded: Int = 0,
    val diffRemoved: Int = 0,
    val isTabClosed: Boolean = false,
    val workspaceDirty: Boolean = false,
    val workspaceUnpushed: Boolean = false,
    /** Auto delivery progress written by the owning machine (`SessionMeta.autoDelivery`). */
    val autoDelivery: CatalogAutoDelivery? = null,
    /** Present for Project group conversations. */
    val projectRun: CatalogProjectRun? = null,
    /**
     * Latest user turn the machine finished, and the latest one that ended in failure (session
     * meta `lastHandledUserMsgId` / `lastFailedUserMsgId`); see [ChatListModel.latestTurnFailed].
     */
    val lastHandledUserMsgId: String? = null,
    val lastFailedUserMsgId: String? = null,
    val lastSeenFailedUserMsgId: String? = null,
    /** The agent asked to show an iOS Simulator / Android Emulator preview (live catalog only, never cached). */
    val iosSimulatorPreviewRequestId: String? = null,
    val androidEmulatorPreviewRequestId: String? = null,
    /** Complete changed-path count, including zero-line changes; null from older daemons. */
    val diffFiles: Int? = null,
    /** Heartbeat timestamp for running/initializing sessions (epoch ms). */
    val lastRunningSeen: Long? = null,
    /** Explicit null detaches from the opener. Missing parent metadata retains the legacy link. */
    val parentConversationId: String? = null,
    val detached: Boolean = false,
    val unreadMessageAt: Long? = null,
    val unreadQuiet: Boolean = false,
) {
    val isAttachedConversation: Boolean
        get() = parentSessionId == null && !detached && (parentConversationId ?: openedBySessionId) != null
    val unreadAt: Long?
        get() = if (isAttachedConversation || unreadQuiet) null else unreadMessageAt ?: lastMessageAt

    // Derived once per immutable row, including copies. Not part of the wire format or equality.
    val activityAt: Long? = listOfNotNull(lastMessageAt, lastRunningSeen, awaitingUserSince).maxOrNull()
        ?: runCatching { java.time.Instant.parse(createdAt).toEpochMilli() }.getOrNull()
    val isBot: Boolean get() = bot?.version == 1
    val isBotBackgroundContext: Boolean get() = isBot && bot?.isBackgroundContext == true
}
/** One repository or folder of a Project group conversation, in placement order (iOS `SessionProjectMember`). */
data class CatalogProjectMember(
    val id: String, val path: String, val kind: String, val depth: Int = 0, val submodule: Boolean = false,
    /** `additional` / `link`: a local folder used in place, with no branch or PR. */
    val access: String? = null,
    val repoFullName: String? = null, val branch: String? = null,
    val diffAdded: Int? = null, val diffRemoved: Int? = null,
    val dirty: Boolean = false, val unpushed: Boolean = false,
    /** The member repository's current PR: the last one recorded for it. */
    val pullRequest: CatalogPullRequest? = null,
    val diffFiles: Int? = null,
) {
    /** Web `repoFullName ?? path`. */
    val identity: String get() = repoFullName ?: path
    val inPlace: Boolean get() = access == "additional" || access == "link"
}
/** The frozen Project group snapshot of a conversation (session meta `projectRun`). */
data class CatalogProjectRun(val id: String, val name: String, val members: List<CatalogProjectMember>) {
    /** Current PRs across members, one per repository. */
    val pullRequests: List<CatalogPullRequest> get() = members.mapNotNull { it.pullRequest }
}
/** Read projection, never a CRDT replica. Optional feature-specific fields come later. */
/** [machineNames] is optional display data (computer id to name); empty from older caches. */
data class CatalogSnapshot(
    val revision: Long,
    val projects: List<CatalogProject>,
    val sessions: List<CatalogSession>,
    val machineIds: List<String>,
    val machineNames: Map<String, String> = emptyMap(),
    /** Computer id to OS (`darwin` / `win32` / `linux`), for its icon. */
    val machineOs: Map<String, String> = emptyMap(),
    val agentUsage: Map<String, ProviderUsage> = emptyMap(),
    /** Computer id to iOS Simulator support (`available` / `upgrade-required`); darwin computers only. */
    val machineSimulators: Map<String, String> = emptyMap(),
    /** Computer id to Android Emulator support (`available`). */
    val machineEmulators: Map<String, String> = emptyMap(),
    /** Computer id to numeric protocol capability versions advertised by its CLI. */
    val machineCapabilities: Map<String, Map<String, Int>> = emptyMap(),
    /** The shared runtime's Status view layout for both scopes; null from older runtimes and caches. */
    val statusView: StatusView? = null,
    /** Workspace pin sections, in order. */
    val pinSections: List<PinSection> = emptyList(),
    /** Computer id to owner user id (`svc_ws_<workspaceId>` for shared workspace Cloud Machines). */
    val machineOwners: Map<String, String> = emptyMap(),
    /** First-class Bots from Workspace Flock (`['bot', botId]`). */
    val bots: List<WorkspaceBot> = emptyList(),
    /** Resolved Bot custom avatar data URLs (`{workspaceId}:ba`) matching active `avatarRev`. */
    val botAvatars: Map<String, String> = emptyMap(),
)
/**
 * One transcript turn. [timestamp] is ISO-8601; [status] is upstream's (`seen` once the agent
 * picked a user turn up, `pending` / `queued` before); [userId] is a user turn's sender;
 * [startedAt] / [endedAt] (epoch ms) time an agent turn; [model] names its model.
 */
data class MessageReference(val start: Int, val end: Int)
/**
 * A quote block in a user turn's shown text (`message_quote` span, quoteVersion 1, read by the
 * runtime as Web `readMessageQuote`): its range and the decoded, read-only snapshot.
 */
data class MessageQuoteBlock(val start: Int, val end: Int, val snapshot: String)
/** A composer quote card: the read-only snapshot of a quoted passage and the reader's comment on it. */
data class MessageQuoteCard(val id: String, val snapshot: String, val comment: String)

data class MessageAuthorRole(
    val id: String,
    val revision: Int,
    val name: String,
    val emoji: String,
)

data class MessageAuthorModel(
    val id: String,
    val name: String? = null,
    val displayName: String,
    val source: String,
)

/** Frozen Agent / Role sender snapshot projected on delegated user turns (`specs/message-author-identity.md`). */
data class MessageAuthor(
    val sessionId: String,
    val turnId: String,
    val agentConfigId: String? = null,
    val cliType: String? = null,
    val agentType: String? = null,
    val brandId: String? = null,
    val name: String,
    val role: MessageAuthorRole? = null,
    val model: MessageAuthorModel? = null,
    val reasoningEffort: String? = null,
    val fastMode: Boolean? = null,
    val planMode: Boolean? = null,
) {
    val displayName: String
        get() = role?.name?.trim()?.takeIf { it.isNotEmpty() } ?: name

    val resolvedEmoji: String?
        get() = role?.let { it.emoji.trim().ifEmpty { "\uD83E\uDEBC" } }
}

data class SessionMessage(
    val id: String,
    val role: String,
    val text: String,
    val streaming: Boolean,
    val references: List<MessageReference> = emptyList(),
    /** A user turn's quote blocks in [text], in order. */
    val quotes: List<MessageQuoteBlock> = emptyList(),
    val timestamp: String? = null,
    val status: String = "",
    val delivered: Boolean = false,
    val userId: String? = null,
    /** Sender author kind (`human`, `agent`, `external`, `system`) when present on the history turn. */
    val authorKind: String? = null,
    val author: MessageAuthor? = null,
    val startedAt: Long? = null,
    val endedAt: Long? = null,
    val permissionWaitMs: Long = 0,
    val metadata: Map<String, String> = emptyMap(),
    val model: String? = null,
    /** The turn's items in order (text, thought, tool steps, plans, notices) for the process view. */
    val items: List<TurnItem> = emptyList(),
    val files: List<FileChange> = emptyList(),
    /** A user turn's attachments (images and files), by display name, in order. */
    val attachments: List<MessageAttachment> = emptyList(),
    val operations: List<OperationEvent> = emptyList(),
    /** An Agent's Role or schedule proposals (system entries), decided with [RuntimeCommand.DecideProposal]. */
    val proposals: List<ProposalCard> = emptyList(),
    /** Web's other system rows: failures, warnings, fork origin, resumed history, worktree scripts. */
    val notices: List<SystemNotice> = emptyList(),
    val userTurnId: String? = null,
    val guideDelivery: String? = null,
    val inputRevision: String? = null,
    val inputResult: String? = null,
    val inputTarget: String? = null,
)

/**
 * One item of a turn, after upstream's session entry summary. Assistant turns render these as
 * prose, folded thought / tool groups and never-folded plans and notices (web `MessageContent`).
 */
/** One session image: read with the account bearer from the Worker's session-images endpoint, or decrypted in RAM when [encryption] is present. */
data class TurnImage(
    val id: String,
    val fileName: String,
    val storageSessionId: String?,
    val width: Int?,
    val height: Int?,
    val encryption: app.lody.android.e2ee.E2eeAttachmentManifest? = null,
) {
    val isEncrypted: Boolean get() = encryption != null
}

/** Reply anchor inside a Bot conversation (`bot_message.replyTo`). */
data class BotReplyRef(
    val targetKind: String,
    val turnId: String,
    val bubbleId: String? = null,
    val threadRootId: String,
    val author: String,
    val previewText: String,
)

/** Action button on a Bot proactive card (`bot_message.card.actions`). */
data class BotActionItem(
    val id: String,
    val label: String,
    val description: String? = null,
    val tone: String? = null,
    val icon: String? = null,
    val intentKind: String,
    val command: String? = null,
    val sessionId: String? = null,
    val prompt: String? = null,
    val mode: String? = null,
)

/** Persisted resolution state of a Bot proactive card action. */
data class BotActionResolution(
    val status: String,
    val resolvedAt: Long = 0L,
    val summary: String? = null,
)

/** Structured proactive action/decision card attached to a Bot bubble or trigger receipt. */
data class BotProactiveCard(
    val kind: String? = null,
    val title: String,
    val summary: String? = null,
    val workItemId: String? = null,
    val actions: List<BotActionItem> = emptyList(),
)

sealed interface TurnItem {
    val id: String

    data class Text(override val id: String, val text: String) : TurnItem
    /** Reasoning prose shown for every provider inside default-closed activity groups (web PR #2812/#2845). */
    data class Thought(override val id: String, val text: String) : TurnItem
    /**
     * A tool step. [kind] is the ACP kind (`execute`, `read`, `edit`, `search`, `fetch`, `think`,
     * `switch_mode`, …); [status] `pending` / `in_progress` / `completed` / `failed`.
     */
    data class Tool(
        override val id: String,
        val kind: String,
        val title: String,
        val status: String,
        val path: String? = null,
        val added: Int? = null,
        val removed: Int? = null,
        val awaitingPermission: Boolean = false,
        /** The runtime holds a detail (command, output, diff) to open under the step. */
        val hasDetail: Boolean = false,
        /** The plan a plan-approval (`switch_mode`) step carries (Claude, Kimi); Codex sends a separate [ProposedPlan]. */
        val plan: String? = null,
        /** The step's permission request, when it has one. */
        val permission: ToolPermission? = null,
    ) : TurnItem
    /**
     * Context compaction (a `tool_call` with `activityKind: context_compaction`, web
     * `isProcessStatusToolCall`): one status line, never a step or part of an activity group.
     */
    data class Compaction(override val id: String, val status: String) : TurnItem {
        val active: Boolean get() = status == "pending" || status == "in_progress"
    }
    /** A proposed plan (Markdown); never folded. [streaming] while the agent still writes it. */
    data class ProposedPlan(
        override val id: String,
        val markdown: String,
        val streaming: Boolean = false,
        val status: String = if (streaming) "delta" else "completed",
        val isLatest: Boolean? = null,
        val turnId: String? = null,
    ) : TurnItem
    /** The agent's checklist (`plan`); never folded. */
    data class Checklist(override val id: String, val entries: List<Pair<String, String>>) : TurnItem
    /**
     * Images the agent sent (`image` / `image_group`); never folded. Consecutive ones (only tool
     * work between them) merge into one fanned stack in [app.lody.android.chat.TurnLayout].
     */
    data class Images(override val id: String, val images: List<TurnImage>) : TurnItem
    /**
     * A file the agent shared (`lody_upload_files`, web `SessionFileCard`): its name, type and
     * size; never folded.
     */
    data class File(
        override val id: String, val fileName: String, val mimeType: String? = null, val sizeBytes: Long? = null,
        val fileId: String = "", val storageSessionId: String? = null, val transport: String? = null,
        val encryption: app.lody.android.e2ee.E2eeAttachmentManifest? = null,
    ) : TurnItem {
        val ref: app.lody.android.chat.SessionFileRef get() = app.lody.android.chat.SessionFileRef(fileId, fileName, storageSessionId, transport, sizeBytes, mimeType, encryption)
    }
    /** A failure or notice the turn ended with; never folded. */
    data class Notice(override val id: String, val text: String, val failure: Boolean) : TurnItem
    /** An Agent's Role, schedule or schedule edit proposal carried on an assistant entry; never folded. */
    data class Proposal(override val id: String, val proposal: ProposalCard) : TurnItem
    /** Explicit Bot bubble / card item in a Bot conversation (`bot_message`). */
    data class BotMessage(
        override val id: String,
        val messageId: String,
        val body: String,
        val images: List<TurnImage> = emptyList(),
        val files: List<TurnItem.File> = emptyList(),
        val replyTo: BotReplyRef? = null,
        val linkedSessionIds: List<String> = emptyList(),
        val card: BotProactiveCard? = null,
        val actionResolutions: Map<String, BotActionResolution> = emptyMap(),
        val createdAt: Long? = null,
    ) : TurnItem {
        val hasBubbleBody: Boolean
            get() = body.isNotBlank() || images.isNotEmpty() || files.isNotEmpty()
    }

    /** Lightweight emoji reaction from a Bot onto a user turn (`bot_reaction`). */
    data class BotReaction(
        override val id: String,
        val emoji: String,
        val targetTurnId: String? = null,
        val createdAt: Long? = null,
    ) : TurnItem

    /** Live status label emitted by a Bot while working (`bot_status`). */
    data class BotStatus(
        override val id: String,
        val status: String,
        val updatedAt: Long? = null,
    ) : TurnItem

    /** Structured Bot notice carried on an assistant turn (`bot_collab_request` / `bot_trigger_receipt`). */
    data class BotNotice(
        override val id: String,
        val notice: SystemNotice,
    ) : TurnItem

    /**
     * A background task or sub-agent run (web `subagent_task`). [state]: `pending` / `running` /
     * `completed` / `failed` / `cancelled` / `unknown`; [latest] its latest step while it runs;
     * [steps] its own run's items, for its detail sheet.
     */
    data class Task(
        override val id: String,
        val actor: String,
        val description: String,
        val state: String,
        val latest: String = "",
        val result: String = "",
        val background: Boolean = false,
        val steps: List<TurnItem> = emptyList(),
        /** Web `groupOf`, from the runtime: `subagents` (agent runs) or `tasks` (commands, MCP tasks, monitors, wakeups). */
        val group: String = "subagents",
        val startedAtEpochSeconds: Double? = null,
        val endedAtEpochSeconds: Double? = null,
        val modelId: String? = null,
        val reasoningEffort: String? = null,
        val totalTokens: Long? = null,
        val toolCallCount: Int? = null,
    ) : TurnItem {
        val running: Boolean get() = state == "pending" || state == "running"
        val needsLiveTimer: Boolean get() = running && startedAtEpochSeconds != null
    }
}

/**
 * One per-field run-config override on a turn:
 * - [Inherit] omits the field on the wire so upstream keeps `composerBaseline`.
 * - [Clear] sends explicit `null` to clear an incompatible inherited field (e.g. effort after model switch).
 * - [Set] sends a non-blank explicit value.
 */
sealed interface FieldUpdate<out T : Any> {
    data object Inherit : FieldUpdate<Nothing>
    data object Clear : FieldUpdate<Nothing>
    data class Set<out T : Any>(val value: T) : FieldUpdate<T>

    val valueOrNull: T? get() = (this as? Set)?.value
    val isEdited: Boolean get() = this !is Inherit
}

/** Per-field run-config overrides carried by a turn; the default instance inherits the entire baseline. */
data class TurnRunConfig(
    val model: FieldUpdate<String> = FieldUpdate.Inherit,
    val effort: FieldUpdate<String> = FieldUpdate.Inherit,
    val modeId: String? = null,
    val reasoningEffortConfigId: String? = null,
    val configOptionValues: Map<String, Any> = emptyMap(),
) {
    val hasOverrides: Boolean
        get() = model.isEdited || effort.isEdited || modeId != null || configOptionValues.isNotEmpty()

    companion object {
        fun fromCreation(request: CreateRequest): TurnRunConfig = TurnRunConfig(
            model = request.modelId?.takeIf { it.isNotBlank() }?.let { FieldUpdate.Set(it) } ?: FieldUpdate.Inherit,
            effort = request.effort?.takeIf { it.isNotBlank() }?.let { FieldUpdate.Set(it) } ?: FieldUpdate.Inherit,
            modeId = request.modeId?.takeIf { it.isNotBlank() },
            reasoningEffortConfigId = request.reasoningEffortConfigId?.takeIf { it.isNotBlank() },
            configOptionValues = request.configOptionValues,
        )
    }
}

/** A text turn in an existing conversation; [turnId] is stable so a retry can never duplicate it. */
data class SendTextRequest(
    val sessionId: String,
    val turnId: String,
    val text: String,
    val machineId: String,
    val cliType: String,
    val agentType: String,
    val resume: String? = null,
    val queue: Boolean = false,
    /** Per-field composer run-config overrides; untouched fields stay [FieldUpdate.Inherit] so upstream keeps the session baseline. */
    val runConfig: TurnRunConfig = TurnRunConfig(),
    /** Uploaded attachment blocks (`image` / `file`, server references only), in order. */
    val attachments: List<org.json.JSONObject> = emptyList(),
    /** The turn's Agent Role (web session composer); [RoleSend.Inherit] omits it. */
    val role: RoleSend = RoleSend.Inherit,
    /** The session's own Agent Config, which a Role must be bound to. */
    val agentConfigId: String? = null,
    val switchAgent: Boolean = false,
    /** Steer the running reply instead of queueing (the "Guide" preference, when the agent can steer). */
    val guide: Boolean = false,
    /** Quote cards, in order; the runtime appends them after [text] in the Web wire format. */
    val quotes: List<MessageQuoteCard> = emptyList(),
    /** Explicit per-turn MCP server IDs (including empty list to disable all); null inherits the session's previous selection. */
    val mcpServerIds: List<String>? = null,
    /** The project's MCP default key for a created session's first turn (absent on later turns). */
    val projectMcpKey: String? = null,
    /** Bound before uploading. A later active assistant cannot replace it. */
    val steerTarget: String? = null,
    /** Opaque canonical request persisted before submitting an owner dispatch. */
    val ownedRequest: String? = null,
    val ownedRevision: String? = null,
)
/** What a turn says about its Agent Role: inherit the latest turn's, an explicit None, or a Role. */
sealed interface RoleSend {
    data object Inherit : RoleSend
    data object None : RoleSend
    data class Role(val id: String) : RoleSend
}
/**
 * A turn's attachment; [turnImage] is the addressable picture and [file] an uploaded file the
 * reader can open. [localUri] is a picture the device still holds from the picker, drawn as its
 * tile until the uploaded image is addressable (iOS `ChatMessageAttachment.localURI`).
 */
data class MessageAttachment(
    val name: String, val image: Boolean,
    val turnImage: TurnImage? = null,
    val file: app.lody.android.chat.SessionFileRef? = null,
    val localUri: String? = null,
    val mimeType: String? = null,
)
/**
 * The latest user turn's run config (runtime session `composer`), what the next turn would use.
 * [roleKnown] is false when the turn says nothing about a Role; then [agentRoleId] null is
 * unknown rather than an explicit None.
 */
data class RunChoice(
    val modelId: String? = null, val modeId: String? = null, val effort: String? = null,
    val configOptionValues: Map<String, Any> = emptyMap(),
    val agentRoleId: String? = null, val roleKnown: Boolean = false,
    val mcpServerIds: List<String>? = null,
    val pendingAgentConfigId: String? = null,
)

/** One workspace MCP server listed for the composer's `+` picker (secrets never cross the bridge). */
data class McpServerItem(
    val id: String,
    val name: String,
    val transport: String,
    val description: String? = null,
    val connectionSummary: String? = null,
    val enabledByDefault: Boolean = false,
)

/** Workspace MCP servers and normalized per-project default overrides (`projectDefaults`). */
data class McpCatalog(
    val servers: List<McpServerItem> = emptyList(),
    val projectDefaults: Map<String, List<String>> = emptyMap(),
    val synced: Boolean = false,
)
data class RoostHistorySync(
    val source: Source,
    val phase: Phase,
    val httpStatus: Int? = null,
    val writeBlocked: Boolean = false,
) {
    enum class Source { Streams }
    enum class Phase(val wireValue: String) {
        Idle("idle"),
        Checking("checking"),
        Syncing("syncing"),
        Ready("ready"),
        Retrying("retrying"),
        Refused("refused"),
    }

    /** Web `hasRoostHistorySyncNotice`: healthy history (`idle` / `ready` and writable) shows nothing. */
    val hasNotice: Boolean
        get() = (phase != Phase.Idle && phase != Phase.Ready) || writeBlocked
}

data class QueuedAttachment(
    val editId: String,
    val type: String,
    val fileName: String? = null,
    val imageId: String? = null,
    val fileId: String? = null,
    val mimeType: String? = null,
    val sizeBytes: Long? = null,
    val storageSessionId: String? = null,
    val path: String? = null,
    val lineNumber: Int? = null,
    /** Normalized runtime reference including the upload manifest, kept locally across edit recovery. */
    val savedReference: String? = null,
) {
    val displayName: String
        get() = fileName?.takeIf { it.isNotBlank() }
            ?: path?.takeIf { it.isNotBlank() }?.let { if (lineNumber != null) "$it:$lineNumber" else it }
            ?: type
}

data class QueuedQuote(
    val id: String,
    val text: String,
    val comment: String = "",
)

data class QueuedRunConfig(
    val modelId: String? = null,
    val modeId: String? = null,
    val effort: String? = null,
    val configOptionValues: Map<String, Any> = emptyMap(),
    val agentRoleId: String? = null,
    val roleKnown: Boolean = false,
    val agentRoleName: String? = null,
)

data class QueueSource(
    val id: String,
    val cid: String,
    val revision: String,
    val operationId: String,
)

data class QueuedMessage(
    val cid: String,
    val id: String,
    val task: String,
    val displayText: String,
    val editText: String,
    val quotes: List<QueuedQuote> = emptyList(),
    val attachments: List<QueuedAttachment> = emptyList(),
    val userId: String? = null,
    val userName: String? = null,
    val timestamp: String? = null,
    val paused: Boolean = false,
    val isEditing: Boolean = false,
    val editingStartedAt: Long? = null,
    val steering: Boolean = false,
    val canSteer: Boolean = true,
    val runConfig: QueuedRunConfig? = null,
    val revision: String? = null,
)

/** Ephemeral remote execution phase for an open session (cloning, resuming, starting agent, finalizing). */
data class LiveSessionStatus(
    val type: String,
    val stage: String? = null,
    val detail: String? = null,
    val phase: String? = null,
    val activity: String? = null,
)

/** [preview]: the session's managed web preview candidate, null without one. */
data class SessionSnapshot(
    val id: String,
    val status: String,
    val messages: List<SessionMessage>,
    val queuedMessages: List<QueuedMessage> = emptyList(),
    val composer: RunChoice? = null,
    val usage: SessionUsage? = null,
    val preview: BrowserPreview? = null,
    val historyHasMore: Boolean = false,
    val historyLoading: Boolean = false,
    /** User turns plus queued inputs, as the free-plan turn quota counts them; null when unknown. */
    val billableTurnCount: Int? = null,
    val sendReady: Boolean = status == "live",
    val controlReady: Boolean = status == "live",
    val historySync: RoostHistorySync? = null,
    val historyStart: Int? = null,
    val historyAnchorId: String? = null,
    val composerTurnKey: String? = null,
    val liveStatus: LiveSessionStatus? = null,
    val overflow: Boolean = false,
)
data class MachineResources(
    val cp: Int,
    val cc: Int,
    val mu: Int,
    val mt: Int,
    val df: Int? = null,
    val dt: Int? = null,
)
data class MachinePresenceInfo(
    val live: Boolean = false,
    val onlineMachineIds: Set<String> = emptySet(),
    val machineResources: Map<String, MachineResources> = emptyMap(),
)
/** Validated non-blank, length-bounded advisory prompt suggestion text. */
@JvmInline
value class PromptSuggestionText private constructor(val value: String) {
    companion object {
        const val MAX_LENGTH = 16_384

        fun parse(raw: String?): PromptSuggestionText? =
            raw?.takeIf { it.isNotBlank() && it.length <= MAX_LENGTH }?.let(::PromptSuggestionText)
    }
}

/** One validated advisory next-prompt suggestion for a conversation (`?ephemeral=prompt-suggestions`). */
@ConsistentCopyVisibility
data class PromptSuggestionEntry private constructor(
    val machineId: String,
    val sessionId: String,
    val text: PromptSuggestionText,
) {
    companion object {
        const val MAX_ID_LENGTH = 256
        const val MAX_ENTRIES = 512

        fun parse(machineId: String?, sessionId: String?, text: String?): PromptSuggestionEntry? {
            val validMachine = machineId?.takeIf { it.isNotBlank() && it.length <= MAX_ID_LENGTH } ?: return null
            val validSession = sessionId?.takeIf { it.isNotBlank() && it.length <= MAX_ID_LENGTH } ?: return null
            val validText = PromptSuggestionText.parse(text) ?: return null
            return PromptSuggestionEntry(machineId = validMachine, sessionId = validSession, text = validText)
        }
    }
}
sealed interface RuntimeEvent {
    data class ProvidersChanged(val machineId: String) : RuntimeEvent
    data object RolesChanged : RuntimeEvent
    data object McpCatalogChanged : RuntimeEvent
    data class ProviderProgress(val machineId: String, val id: String, val status: String, val percent: Float?) : RuntimeEvent
    /** A refresh is reading [modelName]'s options, [index] of [total] (1-based). */
    data class ProviderRefreshProgress(val machineId: String, val id: String, val modelName: String, val index: Int, val total: Int) : RuntimeEvent
    data class PresenceUpdated(val presence: MachinePresenceInfo) : RuntimeEvent
    data class PromptSuggestionsUpdated(val suggestions: List<PromptSuggestionEntry>) : RuntimeEvent
    data class CreationChanged(val key: String = "") : RuntimeEvent
    data class SessionUpdated(val snapshot: SessionSnapshot) : RuntimeEvent
    data class SessionCached(val snapshot: SessionSnapshot) : RuntimeEvent
    data class TodayPageUpdated(val page: app.lody.android.today.TodayPageModel) : RuntimeEvent
    data class TodayDatesChanged(val workspaceId: String, val userId: String, val dates: List<String>) : RuntimeEvent
    data class CatalogUpdated(val snapshot: CatalogSnapshot) : RuntimeEvent
    data class Synced(val revision: Long, val streams: Int) : RuntimeEvent
    data class SyncFailed(val reason: String) : RuntimeEvent
    data object GrantRequested : RuntimeEvent
    /** The runtime asks the native host to mint a preview proof's request token for [intent] (JSON). */
    data class MachineTokenRequested(val requestId: String, val operation: String, val intent: String) : RuntimeEvent
}
/** Stamped at source receipt, before any coroutine buffering. */
data class RuntimeEmission(val generation: Long, val event: RuntimeEvent)
data class ScopedRuntimeEvent(val scope: RuntimeScope, val event: RuntimeEvent, val generation: Long)
data class OwnedRuntimeState(
    val scope: RuntimeScope? = null,
    val status: RuntimeStatus = RuntimeStatus(),
    val active: Boolean = true,
)

/** Stage-2 port. Phase 1 has no credential provider implementation or cloud capability. */
fun interface GrantProvider { suspend fun request(scope: RuntimeScope): ShortLivedGrant }
/** Reads [scope]'s workspace plan projection with the verified account; null (or a throw) fails open. */
fun interface BillingProvider { suspend fun entitlement(scope: RuntimeScope): org.json.JSONObject? }
/** Supported short-lived machine request-token operations minted through the verified account. */
enum class MachineTokenOperation(val wire: String, val path: String) {
    RpcContext("rpcContext", "/api/query"),
    RpcIdentity("rpcIdentity", "/api/rpc/identity"),
    PreviewToken("previewToken", "/api/session-preview/request-token"),
    AutomationToken("automationToken", "/api/session-automation/request-token");

    companion object {
        fun fromWire(value: String): MachineTokenOperation? = entries.firstOrNull { it.wire == value }
    }
}

sealed interface MachineTokenResult {
    data class Token(val value: String) : MachineTokenResult
    data class Refused(val status: Int) : MachineTokenResult
}

/**
 * Mints one short-lived machine control request token (preview or automation) for [scope]
 * with the verified account; throws on transport, auth, or contract validation failures.
 */
fun interface MachineTokenProvider {
    suspend fun mint(scope: RuntimeScope, operation: MachineTokenOperation, intent: org.json.JSONObject): MachineTokenResult
}
class ShortLivedGrant(
    val token: String,
    val gatewayBaseUrl: String,
    val expiresIn: Int,
    private val receivedAtNanos: Long = System.nanoTime(),
    val shardHostSuffix: String? = null,
    /** Server-selected alternative Streams routes for this user; empty means the gateway only. */
    val routeCandidates: List<String> = emptyList(),
) {
    init { require(token.isNotBlank()); require(expiresIn in 1..86_400) }
    fun remainingSeconds(nowNanos: Long = System.nanoTime()): Int =
        (expiresIn - ((nowNanos - receivedAtNanos).coerceAtLeast(0) / 1_000_000_000L)).coerceAtLeast(0).toInt()
    override fun toString() = "ShortLivedGrant(token=<redacted>, expiresIn=$expiresIn)"
}

/**
 * A tool step's detail, after upstream `itemDetail`: its content blocks in order. [truncated] when
 * the runtime cut a long detail; the rest stays on desktop.
 */
data class StepDetail(
    val blocks: List<StepBlock>,
    val truncated: Boolean = false,
    /** An answered ask-user-question's answers by question key (the outcome's `_meta`), each as its labels or text. */
    val answers: Map<String, List<String>> = emptyMap(),
    /** Formatted raw input fallback when the tool carried input outside its content blocks. */
    val rawInput: String? = null,
)

/** A tool step's permission request (web `permissionRequest`): [pending] until answered or withdrawn. */
data class ToolPermission(
    val requestId: String,
    val pending: Boolean,
    val options: List<PermissionOption>,
    /** An ask-user-question request (runtime `kind`), answered with [questions]. */
    val question: Boolean = false,
    /** The questions, or null when absent or malformed: such a question is not answerable here. */
    val questions: QuestionMeta? = null,
    /** The option a settled request was answered with (runtime `chosenOptionId`). */
    val chosenOptionId: String? = null,
    /** A settled request that was withdrawn (cancelled), not answered. */
    val withdrawn: Boolean = false,
) {
    /**
     * Desktop `resolveSuggestedOptionId`: a request that leads with a refusal suggests the first
     * one-time refusal; otherwise the first one-time allow, never an "always"; else the first option.
     */
    val suggested: PermissionOption? get() {
        val first = options.firstOrNull() ?: return null
        if (first.tone == "reject" || first.tone == "rejectAlways") options.firstOrNull { it.tone == "reject" }?.let { return it }
        return options.firstOrNull { it.tone == "allow" } ?: first
    }
}

/** Ask-user-question metadata as the runtime normalized it (`parseQuestionMeta`). */
data class QuestionMeta(val questions: List<Question>, val allowCustomAnswer: Boolean) {
    data class Option(val label: String, val description: String? = null, val preview: String? = null)
    data class Question(
        val id: String?, val header: String, val question: String, val options: List<Option>,
        val multiSelect: Boolean, val allowCustomAnswer: Boolean? = null, val isSecret: Boolean = false,
    )

    /** Runtime `questionAnswerKey`: the first of id, question, header that is non-blank and unique, else the index. */
    fun key(index: Int): String {
        val question = questions[index]
        for (field in listOf<(Question) -> String?>({ it.id }, { it.question }, { it.header })) {
            val value = field(question)
            if (!value.isNullOrBlank() && questions.count { field(it) == value } == 1) return value
        }
        return index.toString()
    }

    /** Runtime `questionAllowsText`. */
    fun allowsText(index: Int): Boolean = questions[index].let { it.options.isEmpty() || (it.allowCustomAnswer ?: allowCustomAnswer) }
}

/** One option the provider offers; [kind] is ACP's `allow_once` / `allow_always` / `reject_once` / …. */
data class PermissionOption(val optionId: String, val name: String, val kind: String?) {
    val allows: Boolean get() = kind?.startsWith("allow") == true
    /** Desktop `resolvePermissionOptionTone`: `allow`, `allowAlways`, `reject` (also Lody's `deny`), `rejectAlways` or `other`. */
    val tone: String get() = when (kind) {
        "allow_once" -> "allow"
        "allow_always" -> "allowAlways"
        "reject_once", "deny" -> "reject"
        "reject_always" -> "rejectAlways"
        else -> "other"
    }
}

sealed interface StepBlock {
    data class Command(val command: String, val cwd: String? = null) : StepBlock
    data class Code(val code: String) : StepBlock
    data class Output(val text: String, val exitCode: Int? = null) : StepBlock
    data class Diff(val path: String, val oldText: String, val newText: String) : StepBlock
    data class Text(val text: String) : StepBlock
    data class Image(val mimeType: String, val bytes: ByteArray, val fileName: String = "image") : StepBlock {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Image) return false
            return mimeType == other.mimeType && fileName == other.fileName && bytes.contentEquals(other.bytes)
        }

        override fun hashCode(): Int {
            var result = mimeType.hashCode()
            result = 31 * result + bytes.contentHashCode()
            result = 31 * result + fileName.hashCode()
            return result
        }
    }
}

/** One file a turn changed (upstream entry `fileDiffs`). */
data class FileChange(val path: String, val added: Int, val removed: Int)

/**
 * One file the working tree changed (upstream `workspaceChanges`); [added] / [removed] are absent
 * when the computer deferred the file's diff, and [kind] is `added` / `deleted` / `modified` when known.
 */
data class WorkspaceChange(
    val path: String,
    val added: Int? = null,
    val removed: Int? = null,
    val kind: String? = null,
)

/** Completeness of a paged Code Collab response (`listDir`, `workspaceChanges`, `fileDiff`, `turnDiff`). */
enum class CodeCollabCoverage(val wire: String) {
    Complete("complete"),
    Partial("partial"),
    Limited("limited");

    companion object {
        fun fromWire(value: String?): CodeCollabCoverage? = when (value) {
            "complete" -> Complete
            "partial" -> Partial
            "limited" -> Limited
            else -> null
        }
    }
}

/** Shared paging bounds for Code Collab v3 native bridge calls. */
object CodeCollabPaging {
    const val DEFAULT_LIMIT = 64
    const val MAX_LIMIT = 128

    fun clampLimit(limit: Int?): Int? = limit?.coerceIn(1, MAX_LIMIT)
}

/** The working tree's changed files, or why the computer could not list them (upstream `workspaceChanges`). */
sealed interface WorkspaceChanges {
    data class Ready(
        val files: List<WorkspaceChange>,
        val nextCursor: String? = null,
        val coverage: CodeCollabCoverage? = null,
        val truncated: Boolean = false,
    ) : WorkspaceChanges {
        val hasMore: Boolean get() = !nextCursor.isNullOrEmpty()
        val isLimited: Boolean get() = when (coverage) {
            CodeCollabCoverage.Limited -> true
            CodeCollabCoverage.Complete, CodeCollabCoverage.Partial -> false
            null -> truncated && !hasMore
        }
    }
    data class Unavailable(val reason: String) : WorkspaceChanges
}

/**
 * A file's text before and after a turn (upstream `turnDiff`). [oldText] / [newText] are null for a
 * side that is not text (binary, too large); [unavailable] carries the computer's reason when it
 * could not produce the diff (offline, file gone).
 */
data class FileDiff(
    val path: String,
    val oldText: String?,
    val newText: String?,
    val added: Int? = null,
    val removed: Int? = null,
    val unavailable: String? = null,
    /** What the new side is compared against: `turn` (the turn's start) or `current` (now). */
    val base: String? = null,
    /** The computer refused a side as `too_large`; it is text, but not enough was sent to diff. */
    val tooLarge: Boolean = false,
    val nextCursor: String? = null,
    val coverage: CodeCollabCoverage? = null,
    val truncated: Boolean = false,
) {
    val hasMore: Boolean get() = !nextCursor.isNullOrEmpty()
    val isLimited: Boolean get() = when (coverage) {
        CodeCollabCoverage.Limited -> true
        CodeCollabCoverage.Complete, CodeCollabCoverage.Partial -> false
        null -> truncated && !hasMore
    }
}

/** One folder of a local project (upstream `DirectoryListing`): folders first, then files, by name. */
data class DirectoryListing(
    val entries: List<DirectoryEntry>,
    val truncated: Boolean,
    val nextCursor: String? = null,
    val coverage: CodeCollabCoverage? = null,
) {
    val hasMore: Boolean get() = !nextCursor.isNullOrEmpty()
    val isLimited: Boolean get() = when (coverage) {
        CodeCollabCoverage.Limited -> true
        CodeCollabCoverage.Complete, CodeCollabCoverage.Partial -> false
        null -> truncated && !hasMore
    }
}
data class DirectoryEntry(val name: String, val directory: Boolean)

/** One file read from the session's computer (upstream `FileContent`). */
sealed interface FileContent {
    val path: String
    data class Text(override val path: String, val text: String, val bytes: Long) : FileContent
    /** [base64] carries the body so an HTML preview can serve images and fonts it names. */
    data class Binary(override val path: String, val bytes: Long, val mimeType: String? = null, val base64: String = "") : FileContent
    /** The computer's refusal (`file_not_found`, `too_large`, `permission_denied`, …). */
    data class Failed(override val path: String, val code: String) : FileContent
}

/** One chunk from `file/download-chunk` (upstream `FileChunk`). */
sealed interface FileChunk {
    val path: String
    data class Ok(
        override val path: String,
        val revision: String,
        val sizeBytes: Long,
        val offset: Long,
        val data: String,
    ) : FileChunk
    data class Failed(override val path: String, val code: String) : FileChunk
}

/** One mention candidate (upstream `MentionCatalog` item); [insertText] defaults to `@path`. */
data class MentionCandidate(
    val path: String, val name: String, val kind: String, val subtitle: String = "", val insertText: String? = null,
    /** A Role's emoji: it leads the row instead of an icon (as the run-config Role row). */
    val emoji: String? = null,
    /** A prompt shortcut's listed revision; a body read ahead belongs to exactly this revision. */
    val revision: String? = null,
) {
    /**
     * Folders browse with the files; prompt shortcuts (listed with the agent's commands, inserting
     * `/shortcut:<slug>`) are their own category, as web's mention menu and iOS.
     */
    val category: String get() = when {
        kind == "directory" -> "file"
        kind == "cmd" && insertText?.startsWith("/shortcut:") == true -> "shortcut"
        else -> kind
    }
}
/** What references come from: a conversation, or the new-chat page's selection (iOS `MentionSource`). */
data class MentionSource(
    val sessionId: String? = null, val projectId: String? = null, val machineId: String? = null,
    val agentConfigId: String? = null, val cliType: String? = null, val agentType: String? = null,
)
data class MentionCatalogPage(val items: List<MentionCandidate>, val truncated: Boolean = false, val incomplete: Boolean = false)

/**
 * A multi-repository project (web Project group): its repositories and local folders start
 * together in one conversation. [machineId] is the computer its local members pin (null: any);
 * [conflict] groups (local members on two computers) cannot start one.
 */
/** A workspace Project group (multi-repository project); only [ownerUserId] may edit it, on desktop. */
data class ProjectGroup(
    val id: String, val name: String, val machineId: String?, val conflict: Boolean, val members: List<ProjectGroupMember>,
    val ownerUserId: String = "",
)
/** [kind] is `github` or `local`; [label] is the repository or the local project's name. */
data class ProjectGroupMember(
    val id: String, val kind: String, val label: String, val path: String,
    val repoFullName: String? = null, val machineId: String? = null,
)

/** Decoded span in [ShareCardMessage.text]: `mention` chip or `quote` snapshot ([label]). */
data class ShareCardReference(
    val start: Int,
    val end: Int,
    val kind: String,
    val label: String,
)

/** Persisted user or assistant prose turn prepared for the conversation share card. */
data class ShareCardMessage(
    val id: String,
    val role: String,
    val text: String,
    val references: List<ShareCardReference> = emptyList(),
    val estimatedTokens: Long = 0,
    val modelName: String? = null,
    val userTurnId: String? = null,
)

/** Session-level share card turns and caption provenance (`conversationShareMessages`). */
data class ConversationShareData(
    val messages: List<ShareCardMessage>,
    val title: String,
    val createdAt: Long,
    val cliType: String? = null,
    val agentType: String? = null,
    val agentName: String? = null,
)

/**
 * The transcript as Markdown (upstream `conversationMarkdown`). An [Empty] transcript copies
 * nothing; a [Ready] one carries the Markdown and every omission the runtime made, which the
 * confirmation names (iOS `describeMarkdown`).
 */
sealed interface ConversationMarkdownResult {
    data object Empty : ConversationMarkdownResult
    data class Ready(
        val markdown: String,
        val estimatedTokens: Long = 0,
        val overBudget: Boolean = false,
        val toolCallsCollapsed: Boolean = false,
        val thinkingTruncated: Boolean = false,
        val terminalTrimmed: Boolean = false,
        val toolResultsTruncated: Int = 0,
    ) : ConversationMarkdownResult
}


