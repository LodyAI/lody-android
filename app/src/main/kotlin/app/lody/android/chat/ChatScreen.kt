// A conversation, after web's mobile session page as it runs in the app: a floating header (round
// back button, title, repo) over the transcript; user turns as large right-aligned bubbles with
// the delivery mark, time and sender above and the avatar beside; agent turns open with the
// process line and run full width; a round scroll-to-latest button; a bordered composer card
// (+, the run-config chip, send) under the action bar (web `SessionInfoBar`: computer, repository
// context, repository actions). iOS counterpart: SessionController.

package app.lody.android.chat

import app.lody.android.designsystem.LodyDropdownMenu as DropdownMenu
import app.lody.android.designsystem.LodyDropdownMenuItem as DropdownMenuItem
import app.lody.android.designsystem.LodyIconButton as IconButton
import app.lody.android.designsystem.LodyTextButton as TextButton
import app.lody.android.designsystem.LodyButton as Button
import app.lody.android.designsystem.dismissOnPreImeBack
import app.lody.android.designsystem.drawInlineTextPills

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import java.text.NumberFormat
import java.util.Locale

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag as semanticsTestTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import app.lody.android.R
import app.lody.android.auth.Account
import app.lody.android.chat.genui.GenuiBridge
import app.lody.android.chat.genui.GenuiHostActions
import app.lody.android.chat.genui.LocalGenuiHostActions
import app.lody.android.chat.genui.LocalGenuiSendPrompt
import app.lody.android.chat.genui.copyTextToClipboard
import app.lody.android.cloud.CloudMachineComposerStrip
import app.lody.android.cloud.CloudMachineDisplayInfo
import app.lody.android.cloud.CloudMachineDisplayState
import app.lody.android.cloud.CloudMachineFormatting
import app.lody.android.designsystem.*
import app.lody.android.runtime.*
import app.lody.android.home.AgentMark
import app.lody.android.home.AppPreferences
import app.lody.android.home.runArchive
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/** What the page knows about the conversation from the catalog, for its header and sending. */
data class ChatContext(
    val title: String,
    val subtitle: String = "",
    val session: CatalogSession? = null,
    val me: Account? = null,
    /** The GitHub repository (`owner/name`) the session works in; empty without one. */
    val tabs: List<CatalogSession> = emptyList(),
    val closedTabs: List<CatalogSession> = emptyList(),
    val relatedSessions: List<CatalogSession> = emptyList(),
    val repository: String = "",
    /** Every GitHub repository whose PRs belong to the project (a multi-repository project's members). */
    val repositories: List<String> = emptyList(),
    val machineName: String = "",
    val machineKind: app.lody.android.create.CreateSessionModel.MachineKind = app.lody.android.create.CreateSessionModel.MachineKind.Laptop,
    /** The computer's iOS Simulator support (`available` / `upgrade-required`; darwin only), null without it. */
    val machineSimulator: String? = null,
    /** The computer advertises the Android Emulator preview. */
    val machineEmulator: Boolean = false,
    /** Numeric protocol capability versions advertised by the session's computer. */
    val machineCapabilities: Map<String, Int> = emptyMap(),
    /** The conversation's Agent Config name from the computer's synced configs, online or not. */
    val agentConfigName: String? = null,
    /** Whether the session's provider advertises subscription quota recovery support (Web `recoverCapacity` availability). */
    val quotaRecoverySupported: Boolean = false,
    /** The conversation's Status view layout row (tier, permissions, opened children), if listed. */
    val statusRow: app.lody.android.runtime.StatusViewRow? = null,
    /** The runtime's resolved parent rows (`statusView.parents`): the sub-conversation tree for actions. */
    val parents: Map<String, String> = emptyMap(),
    /** Where each pinned row sits, so an Undo after settling a pinned conversation pins it back. */
    val pinPlaces: Map<String, app.lody.android.home.ChatListModel.PinPlace> = emptyMap(),
    /** The conversations their parent places (`ChatListModel.following`). */
    val follows: Set<String> = emptySet(),
    /** The member cannot write the workspace (a viewer, from the live member list): no status actions. */
    val readOnly: Boolean = false,
    /** Resolved Bot identity when this conversation belongs to a Workspace Bot; null for ordinary sessions. */
    val bot: ChatBotContext? = null,
    /** Hosting Bot for a Bot-hosted coding session (Desktop `BotHostCrumb`); null for direct Bot chats and ordinary Chats. */
    val hostBot: ChatBotContext? = null,
    /** Active conversations hosted by this Bot when viewing a direct Bot chat. */
    val botHostedSessions: List<app.lody.android.home.HomeBotHostedSession> = emptyList(),
) {
    val isBotConversation: Boolean get() = bot != null || session?.isBot == true
}

/** The More menu's Remote preview submenu model. */
internal data class PreviewMenu(
    val browserLabel: String? = null,
    val browserBusy: Boolean = false,
    val iosDimmed: Boolean = false,
    val onBrowser: () -> Unit = {},
    val onIosSimulator: () -> Unit = {},
    val onAndroidEmulator: () -> Unit = {},
)

/**
 * The conversation More menu's session actions, as iOS `sessionMenuItems` and its neighbours:
 * workspace changes, rename, Change owner, the Copy and Share submenus, archive and delete. A null
 * callback hides its row, so the same header serves draft Tabs and read-only members.
 */
internal data class MoreActions(
    val archived: Boolean = false,
    val onWorkspaceChanges: (() -> Unit)? = null,
    val onFind: (() -> Unit)? = null,
    val onRename: (() -> Unit)? = null,
    val owners: List<OwnerChoice> = emptyList(),
    val onChangeOwner: ((String) -> Unit)? = null,
    val copy: CopyMenu? = null,
    val onShareConversation: (() -> Unit)? = null,
    val onArchive: (() -> Unit)? = null,
    val onDelete: (() -> Unit)? = null,
)

/** One workspace member in the Change owner submenu; [current] checks the conversation's owner. */
internal data class OwnerChoice(val id: String, val name: String, val current: Boolean = false, val image: String? = null)

/** The Copy submenu's links (iOS `copyMenu`); [onBaseBranch] is present only when the session's branch differs from its base, shown as the row's subtitle. */
internal data class CopyMenu(
    val onBaseBranch: (() -> Unit)? = null,
    val baseBranch: String? = null,
    val onPath: () -> Unit = {},
    val onMarkdown: () -> Unit = {},
    val onUrl: () -> Unit = {},
    val onDeeplink: () -> Unit = {},
)

/** Statuses a delete may not interrupt, as iOS `SessionRows.deletionBlocked` / runtime `sessionDeletionBlocked`. */
private val MoreDeletableStatuses = setOf("idle", "pending", "completed", "error")

/** Which page of the More menu is showing; submenus open as a nested panel over their parent row. */
private enum class MorePage { Main, Owner, Copy, Share, Status, Preview }

/** The parent row's icon and title head its nested panel, as a `UIMenu` submenu keeps its parent's. */
private val MorePage.menuIcon: ImageVector
    get() = when (this) {
        MorePage.Owner -> LodyMenuIcons.Owner
        MorePage.Copy -> LodyMenuIcons.Docs
        MorePage.Share -> LodyMenuIcons.Share
        MorePage.Status -> LodyIcons.StateIdle
        MorePage.Preview -> LodyMenuIcons.PlayRectangle
        MorePage.Main -> LodyIcons.More
    }

private val MorePage.menuTitle: Int
    get() = when (this) {
        MorePage.Owner -> R.string.session_owner_change
        MorePage.Copy -> R.string.session_copy_title
        MorePage.Share -> R.string.session_share_title
        MorePage.Status -> R.string.status_menu_title
        MorePage.Preview -> R.string.preview_menu_title
        MorePage.Main -> R.string.bar_more
    }

/** A row of the More menu at a `UIMenu`'s height, shorter than Material's list item. */
@Composable
private fun MoreMenuItem(
    text: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    rowHeight: Dp = LodyMenuItemHeight,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
) {
    DropdownMenuItem(
        text = text,
        onClick = onClick,
        modifier = modifier.height(rowHeight),
        enabled = enabled,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(repository: ChatRepository, scope: RuntimeScope, id: String, context: ChatContext, onBack: () -> Unit, onSelectTab: (String) -> Unit = {}, persistDraft: Boolean = false, statusView: app.lody.android.home.StatusViewService? = null,
    /** Opens a schedule's editor over the conversation (a proposal card's Open). */
    onOpenSchedule: ((String) -> Unit)? = null,
    /** Bumped by the host when its schedule editor closes, so edit proposals read their schedule again. */
    proposalRefresh: Int = 0,
    /** Local unsent Tab (Web draftTabs): skips remote observation and creates the Tab on first send. */
    isDraftTab: Boolean = false,
    /** True when the conversation was unread at entry so the transcript opens at the last user bubble. */
    enteredUnread: Boolean = false,
    onNewTab: ((CatalogSession) -> Unit)? = null,
    onUpdateDraftTab: ((CatalogSession) -> Unit)? = null,
    onSubmitDraftTab: ((CreateRequest) -> Unit)? = null,
    /** Appends this conversation as a Today note mention; null hides the action. */
    onAddToToday: (suspend () -> Unit)? = null,
    /** Opens Today after the user taps "Open" on the "Added to Today" confirmation. */
    onOpenToday: (() -> Unit)? = null,
    /** Opens Today at a specific date/focus/member requested by GenUI (`lody.openToday`). */
    onOpenTodayTarget: ((app.lody.android.today.TodayExternalTarget) -> Unit)? = null,
    /** Routes in-app `https://lody.ai/<ws>/sessions/<id>` and `lody://session/...` links natively. */
    onOpenSessionLink: ((app.lody.android.home.SessionAppLink) -> Unit)? = null,
    /** Navigates between a Bot conversation and its hosted coding sessions (or back to its host Bot). */
    onOpenHostedSession: ((String) -> Unit)? = null,
    /** Leading navigation button in [ChatHeader] (Back on phones, SidebarToggle or None in split layouts). */
    leadingAction: app.lody.android.home.ChatLeadingAction = app.lody.android.home.ChatLeadingAction.Back,
    /** Horizontal safe-drawing sides applied to the conversation surface; narrows beside split panes. */
    horizontalInsetsSides: WindowInsetsSides = WindowInsetsSides.Horizontal,
    /** Optional initial full-text search query (iOS `SessionController(findQuery:)`). */
    initialFindQuery: String = "",
) {
    val isBotConversation = context.isBotConversation
    val latestBotContext by rememberUpdatedState(context.bot)
    var botLiveStatus by remember(id, scope) { mutableStateOf<String?>(null) }
    var status by remember(id, scope) { mutableStateOf("syncing") }
    var syncOverflow by remember(id, scope) { mutableStateOf(false) }
    var liveStatus by remember(id, scope) { mutableStateOf<app.lody.android.runtime.LiveSessionStatus?>(null) }
    var sendReady by remember(id, scope) { mutableStateOf(false) }
    var controlReady by remember(id, scope) { mutableStateOf(false) }
    var connectingShown by remember(id, scope) { mutableStateOf(false) }
    LaunchedEffect(scope, id, status, syncOverflow) {
        if (syncOverflow || status == "live") {
            connectingShown = false
        } else if (status in ChatDisconnectedStatuses) {
            connectingShown = true
        } else {
            connectingShown = false
            delay(4_000L)
            connectingShown = true
        }
    }
    var historyHasMore by remember(id, scope) { mutableStateOf(false) }
    var historyLoading by remember(id, scope) { mutableStateOf(false) }
    // Keep raw message and entry lists out of top-level ChatScreen reads so streaming text ticks
    // only recompose the isolated transcript slot, never the 2,700-line screen, header, or glass chrome.
    val latestMessages = remember(id, scope) { java.util.concurrent.atomic.AtomicReference<List<SessionMessage>>(emptyList()) }
    var authorsByMessage by remember(id, scope) { mutableStateOf<Map<String, String?>>(emptyMap()) }
    var nonQueuedMessageIds by remember(id, scope) { mutableStateOf<Set<String>>(emptySet()) }
    var messageQueuedTurnIds by remember(id, scope) { mutableStateOf<Set<String>>(emptySet()) }
    var settledMessages by remember(id, scope) { mutableStateOf<Set<String>>(emptySet()) }
    var transcriptLoaded by remember(id, scope) { mutableStateOf(false) }
    var hasStreamingAssistant by remember(id, scope) { mutableStateOf(false) }
    var runningTurn by remember(id, scope) { mutableStateOf<String?>(null) }
    var latestUserTurnId by remember(id, scope) { mutableStateOf<String?>(null) }
    var lastMessageStreaming by remember(id, scope) { mutableStateOf<Boolean?>(null) }
    var acceptedPendingReply by remember(id, scope) { mutableStateOf<AcceptedPendingReply?>(null) }
    // Stripped of prose/items so streaming text deltas never recompose top-level ChatScreen.
    var timingMessages by remember(id, scope) { mutableStateOf<List<SessionMessage>>(emptyList()) }
    var retryFailure by remember(id, scope) { mutableStateOf<SystemNotice.Failure?>(null) }
    val decisionHolders = remember(id, scope) { ChatDecisionHolders(scope) }
    var loadedShareEntryIds by remember(id, scope) { mutableStateOf<Set<String>>(emptySet()) }
    var queuedMessages by remember(id, scope) { mutableStateOf(emptyList<QueuedMessage>()) }
    var queueEdit by remember(id, scope) { mutableStateOf<QueueEditState?>(null) }
    var queueBusy by remember(id, scope) { mutableStateOf(false) }
    var steeringQueueId by remember(id, scope) { mutableStateOf<String?>(null) }
    // Optimistic queue deletions: cid -> Pair(turnId, confirmed).
    // Confirmed entries stay hidden until the authoritative snapshot omits them, avoiding flash-back.
    var optimisticQueueRemovals by remember(id, scope) { mutableStateOf<Map<String, Pair<String, Boolean>>>(emptyMap()) }
    val pendingQueueRemovalQueue = remember(id, scope) { ArrayDeque<QueuedMessage>() }
    var queueRemovalJob by remember(id, scope) { mutableStateOf<Job?>(null) }
    var inspectingQueued by remember(id, scope) { mutableStateOf<QueuedMessage?>(null) }
    var readableSnapshot by remember(id, scope) { mutableStateOf<SessionSnapshot?>(null) }
    // Cohesive composer run-config state (snapshot baseline, transcript fallback, turn-fenced edits).
    val usageState = remember(id, scope) { mutableStateOf<app.lody.android.runtime.SessionUsage?>(null) }
    var composerConfig by remember(id, scope) { mutableStateOf(SessionComposerConfigState()) }
    val isQueueEditing by rememberUpdatedState(queueEdit != null)
    // The session's managed web preview candidate (runtime session `preview`).
    var browserCandidate by remember(id, scope) { mutableStateOf<BrowserPreview?>(null) }
    val entriesState = remember(id, scope) { mutableStateOf(emptyList<ChatEntry>()) }
    // Turns this page sent that the transcript has not shown yet (optimistic, never resent).
    var outgoing by remember(id, scope) { mutableStateOf(emptyList<Outgoing>()) }
    var forgetId by remember(id, scope) { mutableStateOf<String?>(null) }
    var recoveringPendingIds by remember(id, scope) { mutableStateOf(emptySet<String>()) }
    var forgotten by remember(id, scope) { mutableStateOf(emptySet<String>()) }
    val draftContext = LocalContext.current.applicationContext
    var scrollToLatest by remember(id, scope) { mutableIntStateOf(0) }
    var prompt by rememberSaveable(id) { mutableStateOf(if (persistDraft) ComposerDrafts.read(draftContext, scope, ComposerDrafts.session(id)) else "") }
    // Kept on the device until sent, so leaving the page or the app dying keeps the typed text.
    LaunchedEffect(scope, id, prompt, queueEdit) { if (persistDraft && queueEdit == null) ComposerDrafts.write(draftContext, scope, ComposerDrafts.session(id), prompt) }
    // The field with its caret and IME composition; the @ panel reads the trigger at the caret.
    var field by remember(id) { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(prompt, androidx.compose.ui.text.TextRange(prompt.length))) }
    LaunchedEffect(prompt) {
        if (field.text != prompt) field = androidx.compose.ui.text.input.TextFieldValue(prompt, androidx.compose.ui.text.TextRange(prompt.length))
    }
    var composerFocused by remember(id) { mutableStateOf(false) }
    // @ references: the catalogs, the panel's levels, and Role labels to resolve at send.
    val mentions = rememberMentionState(id, scope)
    val appContext = LocalContext.current.applicationContext
    LaunchedEffect(scope, id) {
        GenuiBridge.get(appContext).resetForSession("${scope.accountId}:${scope.workspaceId}:$id")
    }
    val coroutines = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val dismissKeyboard: () -> Unit = remember(focusManager, keyboard) {
        { focusManager.clearFocus(); if (keyboard != null) keyboard.hide() }
    }
    val agentName = agentLabel(context.session, context.agentConfigName, stringResource(R.string.settings_agent_kind_custom))
    val meName = context.me?.name.orEmpty()
    // Resolved in composition: the transcript is built off the main thread.
    val application = appContext.applicationContext as app.lody.android.LodyApplication
    // A new chat's first turn lives in the outbox until the transcript proves it written.
    val outboxState by application.sessionOutbox.state.collectAsState()
    val outboxRecords = remember(outboxState, scope, id) {
        outboxState.values.filter { it.scope == scope && it.sessionId == id }
    }
    val outboxRecord = outboxRecords.lastOrNull()
    val creation = outboxRecord?.takeIf { it.creation != null }
    // Agent images in this conversation, read with the verified account via Coil 3 (iOS `ChatImageCell`).
    val sessionImageContext = remember(scope, id) { SessionImageContext(scope.accountId, scope.workspaceId, id) }
    // Files in this conversation, read with the verified account (iOS `openAttachment`).
    val sessionFiles = rememberSessionFileOpener(application.sessionFiles, scope, id)
    var localVideoPlayer by remember { mutableStateOf<VideoPlayerTarget.Local?>(null) }
    val accountState by application.account.state.collectAsState()
    var members by remember(scope) { mutableStateOf(emptyMap<String, app.lody.android.auth.WorkspaceMember>()) }
    LaunchedEffect(scope, accountState.verified) {
        application.members.observe(scope).collect { members = it }
    }
    val memberLabel = stringResource(R.string.chat_member)
    val workedFormat = stringResource(R.string.chat_worked_for)
    val durationSeconds = stringResource(R.string.message_seconds)
    val durationMinutes = stringResource(R.string.message_minutes_seconds)
    val durationHours = stringResource(R.string.message_hours_minutes_seconds)
    val isDarkTheme by rememberUpdatedState(LodyTheme.colors.bgBase.luminance() < 0.5f)
    // The session may not exist until the outbox's creation write answers; once it has, the
    // record's creation is dropped (iOS `dropCreation`), so the conversation is observable.
    val deferObserve = isDraftTab || (creation != null &&
        creation.phase in setOf("creating", "waiting", "sending", "failed"))
    val connectionClosedOrDraft = context.session?.isTabClosed == true || isDraftTab
    LaunchedEffect(scope, id, deferObserve, connectionClosedOrDraft, isBotConversation) {
        if (deferObserve) return@LaunchedEffect
        val repair = QuickJsMarkdownRepair.fromAssets(appContext)
        val rendered = mutableMapOf<String, Triple<SessionMessage, Long?, ChatEntry>>()
        // Prose items keep their Markdown while `(text, streaming)` is unchanged, and reuse an
        // incremental `StreamingMarkdownSession` so only the growing tail block is repaired/parsed.
        val proseCache = mutableMapOf<String, Triple<String, Boolean, MarkdownBlocks>>()
        val proseSessions = mutableMapOf<String, StreamingMarkdownSession>()
        try {
            val updates = repository.observe(
                scope,
                id,
                historyStart = { readableSnapshot?.historyStart },
                historyAnchorId = { readableSnapshot?.historyAnchorId },
                autoReconnect = !connectionClosedOrDraft,
            ).conflate().produceIn(this)
            // Network snapshots stay authoritative; the pacer only reveals the streaming tail
            // between them (iOS `ChatStream`), draining smoothly at ~30 fps with O(1) tail updates.
            val pacer = TranscriptStreamPacer()
            val animate = android.animation.ValueAnimator.areAnimatorsEnabled()
            var latest: SessionSnapshot? = null
            while (true) {
                val received = if (pacer.hasPending) updates.tryReceive().getOrNull()
                else updates.receiveCatching().getOrNull() ?: break
                val tickStartMs = android.os.SystemClock.uptimeMillis()
                val now = System.nanoTime() / 1_000_000_000.0
                val wasIdle = !pacer.hasPending
                if (received != null) {
                    latest = received.shown(readableSnapshot).also { pacer.receive(it.messages, animate, now) }
                    if (received.readable) readableSnapshot = received
                }
                val snapshot = latest ?: continue
                // When a fresh burst arrives from idle, advance one frame immediately instead of
                // wasting a full cadence interval with elapsed == 0.
                pacer.advance(if (wasIdle && pacer.hasPending) now + 0.032 else now)
                val (nextHasStreamingAssistant, nextRunningTurn) = assistantTurnFacts(snapshot.messages)
                val paced = pacer.presentation()
                val prewarmDark = isDarkTheme
                val currentBotContext = latestBotContext
                val nextEntries = withContext(Dispatchers.Default) {
                    val transcriptMessages = paced.filterNot { it.role == "user" && it.status == "queued" }
                    if (isBotConversation) {
                        val activeKeys = HashSet<String>(transcriptMessages.size)
                        val projected = BotStreamModel.projectEntries(
                            transcriptMessages = transcriptMessages,
                            botContext = currentBotContext,
                            formatTime = ::turnTime,
                            parseMarkdown = { cacheKey, text ->
                                activeKeys += cacheKey
                                proseCache[cacheKey]?.takeIf { it.first == text && !it.second }?.third
                                    ?: proseSessions.getOrPut(cacheKey) { StreamingMarkdownSession() }
                                        .update(text, streaming = false, repair = repair, prewarmCodeDark = prewarmDark)
                                        .also { proseCache[cacheKey] = Triple(text, false, it) }
                            },
                        )
                        proseCache.keys.retainAll(activeKeys)
                        proseSessions.keys.retainAll(activeKeys)
                        projected
                    } else {
                    // The transcript can retain an unfinished turn after a daemon crash.
                    // Preserve its Stop target, but only animate the live assistant.
                    val liveTurn = nextRunningTurn.takeIf { snapshot.liveStatus != null }
                    val next = transcriptMessages.mapIndexed { index, message ->
                        val pairedStart = if (message.role == "assistant") pairedTurnStartEpochMs(transcriptMessages, index) else null
                        val working = message.streaming && message.id == liveTurn
                        rendered[message.id]?.takeIf {
                            it.first == message && it.second == pairedStart &&
                                ((it.third as? ChatEntry.Assistant)?.working == true) == working
                        }?.third ?: when (message.role) {
                            "system" -> ChatEntry.Operations(message.id, message.operations, message.proposals, message.notices)
                            "user" -> ChatEntry.User(
                                message.id, message.text,
                                TurnIdentity(message.author?.displayName.orEmpty(), time = turnTime(message.timestamp), agent = message.author),
                                if (message.inputRevision != null && !message.delivered) {
                                    if (message.inputResult == "delivery_unknown") Delivery.Unknown else Delivery.Sent
                                } else delivery(message.status, delivered = message.delivered),
                                message.attachments,
                                message.references,
                                message.quotes,
                                message.guideDelivery,
                            )
                            else -> {
                                val items = message.items.ifEmpty {
                                    if (message.text.isNotEmpty()) listOf(TurnItem.Text(message.id, message.text)) else emptyList()
                                }
                                val growing = items.lastOrNull { it is TurnItem.Text || it is TurnItem.Thought || it is TurnItem.ProposedPlan }?.id
                                val prose = items.mapNotNull { item ->
                                    val text = when (item) {
                                        is TurnItem.Text -> item.text
                                        is TurnItem.Thought -> item.text
                                        is TurnItem.ProposedPlan -> item.markdown
                                        // The plan a plan-approval step carries (Claude, Kimi).
                                        is TurnItem.Tool -> item.plan ?: return@mapNotNull null
                                        else -> return@mapNotNull null
                                    }
                                    val streaming = message.streaming && item.id == growing
                                    val cacheKey = "${message.id}:${item.id}"
                                    val cached = proseCache[cacheKey]?.takeIf { it.first == text && it.second == streaming }?.third
                                    val blocks = cached ?: proseSessions.getOrPut(cacheKey) { StreamingMarkdownSession() }
                                        .update(text, streaming, repair, prewarmCodeDark = prewarmDark)
                                        .also { proseCache[cacheKey] = Triple(text, streaming, it) }
                                    item.id to blocks
                                }.toMap()
                                ChatEntry.Assistant(
                                    message.id,
                                    TurnLayout.build(message.id, items, finished = !message.streaming),
                                    prose,
                                    TurnIdentity(message.model?.let { "$agentName · $it" } ?: agentName, time = turnTime(message.timestamp)),
                                    worked(message, workedFormat, durationSeconds, durationMinutes, durationHours, startOverrideMs = pairedStart),
                                    working = working,
                                    files = message.files,
                                    agentCliType = context.session?.cliType,
                                    agentType = context.session?.agentType,
                                    startedAtMs = if (message.streaming) pairedStart else null,
                                    permissionWaitMs = message.permissionWaitMs,
                                )
                            }
                        }.also { rendered[message.id] = Triple(message, pairedStart, it) }
                    }
                    val activeIds = transcriptMessages.mapTo(HashSet(transcriptMessages.size)) { it.id }
                    rendered.keys.retainAll(activeIds)
                    proseCache.keys.retainAll { key -> key.substringBefore(':') in activeIds }
                    proseSessions.keys.retainAll { key -> key.substringBefore(':') in activeIds }
                    next
                    }
                }
                entriesState.value = nextEntries
                val nextEntryIds = nextEntries.mapTo(HashSet(nextEntries.size)) { it.id }
                if (nextEntryIds != loadedShareEntryIds) loadedShareEntryIds = nextEntryIds
                if (received == null) {
                    val elapsedMs = android.os.SystemClock.uptimeMillis() - tickStartMs
                    val waitMs = (32L - elapsedMs).coerceAtLeast(0L)
                    if (waitMs > 0L) delay(waitMs)
                    continue
                }
                val snapMessages = snapshot.messages
                latestMessages.set(snapMessages)
                val nextAuthors = HashMap<String, String?>(snapMessages.size)
                val nextNonQueued = HashSet<String>(snapMessages.size)
                val nextMsgQueued = HashSet<String>()
                var nextLatestUser: String? = null
                for (m in snapMessages) {
                    nextAuthors[m.id] = m.userId
                    if (m.role == "user" && m.status == "queued") {
                        nextMsgQueued += m.id
                    } else {
                        nextNonQueued += m.id
                    }
                    if (m.role == "user") nextLatestUser = m.id
                }
                if (nextAuthors != authorsByMessage) authorsByMessage = nextAuthors
                if (nextNonQueued != nonQueuedMessageIds) nonQueuedMessageIds = nextNonQueued
                if (nextMsgQueued != messageQueuedTurnIds) messageQueuedTurnIds = nextMsgQueued
                val nextSettled = settledTurnIds(snapMessages)
                if (nextSettled != settledMessages) settledMessages = nextSettled
                val nextTimingMessages = snapMessages.map { m ->
                    m.copy(
                        text = "", references = emptyList(), quotes = emptyList(),
                        metadata = emptyMap(), model = null,
                        items = emptyList(), files = emptyList(), attachments = emptyList(),
                        operations = emptyList(), proposals = emptyList(),
                        notices = m.notices.filterIsInstance<SystemNotice.Failure>(),
                    )
                }
                if (nextTimingMessages != timingMessages) timingMessages = nextTimingMessages
                transcriptLoaded = snapMessages.isNotEmpty()
                hasStreamingAssistant = nextHasStreamingAssistant
                runningTurn = nextRunningTurn
                botLiveStatus = if (isBotConversation) BotStreamModel.resolveLiveStatus(snapMessages) else null
                latestUserTurnId = nextLatestUser
                lastMessageStreaming = snapMessages.lastOrNull()?.streaming
                retryFailure = ChatFailures.retryable(snapMessages)
                decisionHolders.updateFromMessages(snapMessages)
                queuedMessages = snapshot.queuedMessages
                if (optimisticQueueRemovals.isNotEmpty()) {
                    val pruned = optimisticQueueRemovals.filter { (cid, entry) ->
                        val (turnId, confirmed) = entry
                        !confirmed || snapshot.queuedMessages.any { it.matchesQueueVersion(cid, turnId) }
                    }
                    if (pruned.size != optimisticQueueRemovals.size) {
                        optimisticQueueRemovals = pruned
                    }
                }
                composerConfig = composerConfig.onSnapshot(snapshot, queueEditing = isQueueEditing)
                browserCandidate = snapshot.preview
                usageState.value = snapshot.usage
                historyHasMore = snapshot.historyHasMore
                historyLoading = snapshot.historyLoading
                status = snapshot.status
                syncOverflow = snapshot.overflow
                liveStatus = snapshot.liveStatus
                sendReady = snapshot.sendReady
                controlReady = snapshot.controlReady
                if (pacer.hasPending) {
                    val elapsedMs = android.os.SystemClock.uptimeMillis() - tickStartMs
                    val waitMs = (32L - elapsedMs).coerceAtLeast(0L)
                    if (waitMs > 0L) delay(waitMs)
                } else {
                    val streamingTail = paced.lastOrNull { it.streaming }
                    if (streamingTail != null) {
                        val tailBlockLen = (nextEntries.lastOrNull { it.id == streamingTail.id } as? ChatEntry.Assistant)
                            ?.prose?.values?.lastOrNull()?.blocks?.lastOrNull()?.length ?: 0
                        val elapsedMs = android.os.SystemClock.uptimeMillis() - tickStartMs
                        val waitMs = (TranscriptScrollMotion.commitIntervalMs(tailBlockLen) - elapsedMs).coerceAtLeast(0L)
                        if (waitMs > 0L) delay(waitMs)
                    }
                }
            }
        } finally { repair.close() }
    }
    // A sent turn leaves the optimistic list once the transcript carries its id; unconfirmed
    // (`unknown`/`uploaded`) records stay actionable until settled or taken over by Roost.
    val queuedTurnIds = remember(messageQueuedTurnIds, queuedMessages) {
        if (queuedMessages.isEmpty()) messageQueuedTurnIds
        else queuedMessages.mapTo(HashSet(queuedMessages.size + messageQueuedTurnIds.size)) { it.id }.apply {
            addAll(messageQueuedTurnIds)
        }
    }
    val landedTurnIds = remember(nonQueuedMessageIds, queuedTurnIds) { nonQueuedMessageIds + queuedTurnIds }
    val inputLandings = remember(readableSnapshot) {
        SessionInputLandings(readableSnapshot?.messages.orEmpty(), readableSnapshot?.queuedMessages.orEmpty())
    }
    LaunchedEffect(scope, id, landedTurnIds, settledMessages, transcriptLoaded, inputLandings, outboxRecords) {
        if (landedTurnIds.isNotEmpty() || transcriptLoaded) {
            val captured = captureAcceptedPendingReply(
                record = application.sessionOutbox.record(scope, id),
                current = acceptedPendingReply,
                busyNow = liveStatus != null,
            )
            if (captured !== acceptedPendingReply) acceptedPendingReply = captured
            application.sessionOutbox.acknowledge(scope, id, landedTurnIds, settledMessages, transcriptLoaded, inputLandings)
        }
    }
    val pending = rememberPendingMessages(
        application.sessionOutbox, scope, id, outboxRecords, outgoing, nonQueuedMessageIds, queuedTurnIds,
        inputLandings, forgotten, status == "live", readableSnapshot == null,
    )
    val pendingTranscript = remember(pending) { pending.filterNot { it.delivery == Delivery.Queued } }
    val visibleQueuedMessages = remember(queuedMessages, optimisticQueueRemovals) {
        queuedMessages.excludingQueueRemovals(optimisticQueueRemovals)
    }
    val queueRows = remember(visibleQueuedMessages, pending) { queueRowsForChat(visibleQueuedMessages, pending) }
    // Composer focus / IME animation must not rebuild every sender row in a long chat.
    // The session does not exist yet: the creation write has not answered `created`. Once it has,
    // a refused or uncertain first turn is an ordinary outbox turn and only `blocksInput` gates
    // fresh input (iOS `blocksInput`).
    val creationUnconfirmed = creationPending(outboxRecord)
    val unconfirmedTurnIds = remember(outboxRecords, forgotten) {
        buildSet {
            for (row in outboxRecords) if (row.needsReconcile && row.turnId !in forgotten) add(row.turnId)
        }
    }
    val pendingEntries = remember(pendingTranscript, members, context.me, memberLabel, mentions.catalogs) {
        pendingTranscript.map {
            // The composer's own labels and chips (the new chat's first turn carries them, as this
            // conversation's catalog may not list its references yet); else this composer's.
            val (shown, references) = it.shown ?: mentions.shown(it.text)
            // Quote cards follow the main text as the runtime composes the turn.
            val (text, blocks) = MessageQuotes.compose(shown, it.quotes)
            ChatEntry.User(it.turnId, text, senderIdentity(null, context.me, members[context.me?.id], memberLabel, turnTime(it.at)), it.delivery, it.attachments, references, blocks, it.guideDelivery)
        }
    }
    val creationNotice = creation?.takeIf {
        creationUnconfirmed && it.phase !in setOf("creating", "waiting", "sending")
    }?.let {
        stringResource(quotaFailure(it.reason) ?: creationFailure(it.reason) ?: if (it.phase == "failed") R.string.create_result_rejected else R.string.create_result_unknown)
    }
    val session = context.session
    var submittingDraft by remember(id, scope) { mutableStateOf(false) }
    val canEdit = context.session?.isTabClosed != true && context.session?.archived != true && !syncOverflow && !creationUnconfirmed && session?.cliType != null && session.agentType != null && (!isDraftTab || !context.readOnly)
    val outboxSending = outboxRecords.any { it.blocksInput }
    // The composer's run config (web's mobile run-config chip): the session's provider choices,
    // read once the conversation is live (or immediately for a local draft Tab).
    var options by remember(id, scope) { mutableStateOf<CreationOptions?>(null) }
    val machineAgents = options?.agents.orEmpty().filter { it.machineId == session?.machineId }
    val switchSupported = !isDraftTab && !context.readOnly && queueEdit == null &&
        (context.machineCapabilities["sessionAgentSwitch"] ?: 0) >= 1 &&
        (composerConfig.history.hasHistoryTurns || composerConfig.latestTurnKey != null)
    val pendingId = composerConfig.snapshotChoice?.pendingAgentConfigId.takeIf { !isDraftTab && queueEdit == null }
    val baseAgentConfigId = pendingId ?: session?.agentConfigId ?: machineAgents.firstOrNull {
        it.cliType == session?.cliType && it.agentType == session.agentType
    }?.id
    val agentSelectable = if (isDraftTab) machineAgents.isNotEmpty()
        else canEdit && switchSupported && machineAgents.any { it.id != baseAgentConfigId }
    val staged = composerConfig.stagedAgent
    val requestedId = staged?.id ?: pendingId?.takeUnless { it == session?.agentConfigId }
    val resolvedAgentConfigId = requestedId ?: baseAgentConfigId
    val selectedAgent = machineAgents.firstOrNull { it.id == resolvedAgentConfigId }
    val selectedName = staged?.name ?: selectedAgent?.name ?: agentName
    val switchTarget = selectedAgent.takeIf { requestedId != null && switchSupported }
    // A queued handover can precede the catalog. Never submit with the previous provider while waiting.
    val turnSession = if (switchTarget == null) session else session?.copy(
        agentConfigId = switchTarget.id, cliType = switchTarget.cliType, agentType = switchTarget.agentType, resume = null, modelName = null,
    )
    val canSend = canEdit && (requestedId == null || switchTarget != null) && !outboxSending && !submittingDraft && (!isDraftTab || resolvedAgentConfigId != null)
    LaunchedEffect(scope, id, turnSession?.projectId, turnSession?.agentConfigId, turnSession?.cliType, turnSession?.agentType, status == "live" || isDraftTab, switchSupported) {
        val session = turnSession ?: return@LaunchedEffect
        if (status != "live" && !isDraftTab) return@LaunchedEffect
        // Draft Tabs and plain/multi-repo chats read workspace-wide options, as `createSession`.
        val project = if (isDraftTab) null else session.projectId.takeUnless { app.lody.android.create.CreateSessionModel.isChat(it) || app.lody.android.create.CreateSessionModel.isGroup(it) }
        // Restore the device's last read before refreshing (create-session rules: restore before
        // refresh, retain on read failure). A computer whose stream or presence is still catching
        // up answers without its agents, and the sheet would otherwise lock Agent and hide Model
        // until it recovers; the new-chat page restores the same cache.
        if (options == null) {
            options = try {
                application.creation.cachedOptions(scope, project)
                    ?: project?.let { application.creation.cachedOptions(scope, null) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        }
        var probed = false
        // The runtime answers before a computer's stream has caught up and leaves its capability
        // out, so a read that failed or did not list this conversation's capability or agent is
        // read again when the options change, never on every render; a retry keeps what an
        // earlier read found (iOS `SessionComposerModel.optionsChanged`). An online agent listed
        // without a capability is probed once, as the new-chat page does.
        suspend fun read(): Boolean {
            // The creation service, not the chat repository, so a read also refreshes the cache
            // that a later open (or the new-chat page) restores.
            val value = try { application.creation.options(scope, project) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { return false }
            val found = value.capability(session.machineId, session.cliType, session.agentType, session.agentConfigId)
            val listed = value.agents.any { it.machineId == session.machineId && it.id == session.agentConfigId }
            options = nextComposerOptions(options, value, session.machineId, session.cliType, session.agentType, session.agentConfigId)
            val config = session.agentConfigId
            val allowCapabilityProbe = runCatching { application.cloudMachines }.getOrNull()
                ?.isNonAwakeCloudMachine(scope.workspaceId, session.machineId, value.onlineMachineIds) != true
            if (found == null && !probed && config != null && listed && allowCapabilityProbe) {
                probed = true
                launch {
                    try { application.creation.refreshCapability(scope, config) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { }
                }
            }
            return found != null && (listed || config == null)
        }
        val ready = read()
        if (isDraftTab || switchSupported) {
            application.creation.observeOptions(scope).collect { read() }
        } else if (!ready) {
            application.creation.observeOptions(scope).firstOrNull { read() }
        }
    }
    var machineOnline by remember(scope, session?.machineId) { mutableStateOf<Boolean?>(null) }
    val cloudRepo = remember(application) { runCatching { application.cloudMachines }.getOrNull() }
    val cloudInfo by remember(cloudRepo, scope.workspaceId, session?.machineId) {
        val mid = session?.machineId
        if (cloudRepo != null && !mid.isNullOrEmpty()) {
            cloudRepo.observeMachineInfo(scope.workspaceId, mid)
        } else {
            emptyFlow()
        }
    }.collectAsState(initial = null)
    var cloudWakeBusy by remember(scope, session?.machineId) { mutableStateOf(false) }
    LaunchedEffect(scope, session?.machineId) {
        application.creation.observeOptions(scope).collect { available ->
            machineOnline = available?.onlineMachineIds?.let { session?.machineId in it }
        }
    }
    val machineReader = remember(application) { MachineDetailsReader(application.account) }
    val loadMachine: suspend () -> MachinePanelData = {
        val details = try { session?.let { machineReader.read(scope, it.machineId) } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        val online = try { application.creation.options(scope, null).onlineMachineIds?.let { session?.machineId in it } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
        MachinePanelData(details?.ownerUserId?.let { members[it] }, details?.shared, online)
    }
    val capability = turnSession?.let { options?.capability(it.machineId, it.cliType, it.agentType, it.agentConfigId) }
    val pendingOverride = outboxRecord?.takeIf { it.edit == null && requestedId == null && it.runConfig.hasOverrides && it.phase !in setOf("sent", "queued") }?.runConfig
    val runConfigLabels = app.lody.android.runtime.rememberRunConfigLabels()
    val resolvedConfig = composerConfig.resolve(
        isDraftTab = isDraftTab,
        catalogModelName = turnSession?.modelName,
        pendingOverride = pendingOverride,
        capability = capability,
        labels = runConfigLabels,
    )
    val modelId = resolvedConfig.model.valueOrNull
    val effort = resolvedConfig.effort.valueOrNull
    val modeId = resolvedConfig.mode.valueOrNull
    val optionValues = resolvedConfig.optionValues
    // Agent Roles (web session composer): only those bound to this conversation's computer and
    // selected agent config. The picked Role (or explicit None)
    // and any unsent local knob override hold until a newer turn lands.
    var roles by remember(scope) { mutableStateOf<List<AgentRole>?>(null) }
    LaunchedEffect(scope) {
        try { application.creation.cachedRoles(scope)?.let { if (roles == null) roles = it } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { }
        if (roles == null) {
            try { roles = repository.roles(scope) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* No Role row until the list loads; turns inherit meanwhile. */ }
        }
        try {
            repository.observeRoles(scope).collect { loaded ->
                if (loaded != null) roles = loaded
            }
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { }
    }
    val durableRole = composerConfig.durableRole
    val durableMcpIds = composerConfig.durableMcpIds
    val roleItems = session?.let {
        if (isDraftTab) SessionRoles.machineItems(roles.orEmpty(), it.machineId, options?.agents.orEmpty())
        else SessionRoles.items(roles.orEmpty(), it.machineId, resolvedAgentConfigId, options?.agents.orEmpty())
    }.orEmpty()
    val runChoice = resolvedConfig.roleChoice
    val activeRole = SessionRoles.active(roleItems, composerConfig.pickedRole, durableRole, resolvedAgentConfigId, runChoice, capability?.reasoningEffortConfigId)
    val pickAgent: (String) -> Unit = pick@{ agentId ->
        if (!agentSelectable || session == null) return@pick
        val next = machineAgents.firstOrNull { it.id == agentId } ?: return@pick
        if (next.id == resolvedAgentConfigId) return@pick
        if (isDraftTab) {
            onUpdateDraftTab?.invoke(session.copy(agentConfigId = next.id, cliType = next.cliType, agentType = next.agentType))
        }
        composerConfig = composerConfig.onAgentSwitched(next.takeUnless { isDraftTab || it.id == baseAgentConfigId })
    }
    val pickRole: (String?) -> Unit = pick@{ roleId ->
        if (roleId == null) { composerConfig = composerConfig.pickRole(SessionRoles.Pick.None); return@pick }
        val item = roleItems.firstOrNull { it.role.id == roleId && it.unavailable == null } ?: return@pick
        if (isDraftTab && session != null && onUpdateDraftTab != null) {
            val targetAgent = machineAgents.firstOrNull { it.id == item.target.agentConfigId } ?: return@pick
            if (targetAgent.id != session.agentConfigId || targetAgent.cliType != session.cliType || targetAgent.agentType != session.agentType) {
                onUpdateDraftTab(session.copy(agentConfigId = targetAgent.id, cliType = targetAgent.cliType, agentType = targetAgent.agentType))
            }
            val targetCap = options?.capability(targetAgent)
            val next = app.lody.android.create.CreateSessionModel.roleChoice(item.target, targetCap?.reasoningEffortConfigId)
            composerConfig = composerConfig.pickRole(
                SessionRoles.Pick.Role(roleId),
                SessionComposerEdits.fromExplicit(next.modelId, next.effort, next.modeId, next.options),
            )
            return@pick
        }
        composerConfig = composerConfig.pickRole(
            SessionRoles.Pick.Role(roleId),
            composerConfig.edits.withRoleApplied(item, runChoice, capability),
        )
    }
    var runConfig by remember(id) { mutableStateOf(false) }
    // Workspace MCP servers & per-turn selection: existing sessions keep their persisted selection
    // until a newer turn lands; draft Tabs inherit project or workspace defaults until overridden.
    var mcpCatalog by remember(scope) { mutableStateOf<McpCatalog?>(null) }
    LaunchedEffect(scope) {
        if (mcpCatalog == null) {
            try { mcpCatalog = repository.mcpCatalog(scope) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { }
        }
        try {
            repository.observeMcpCatalog(scope).collect { loaded ->
                if (loaded != null) mcpCatalog = loaded
            }
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { }
    }
    val persistedMcpIds = outboxRecord?.mcpServerIds ?: durableMcpIds
    val selectedMcpIds = SessionMcpSelection.resolveSelected(
        catalog = mcpCatalog,
        override = composerConfig.pickedMcpIds,
        persisted = persistedMcpIds,
        existingSession = !isDraftTab,
        projectId = session?.projectId,
    )
    val sendMcpServerIds: List<String>? = when {
        composerConfig.pickedMcpIds != null -> selectedMcpIds
        isDraftTab -> if (mcpCatalog != null) selectedMcpIds else null
        persistedMcpIds != null -> selectedMcpIds
        else -> null
    }
    val composerMcpState = mcpCatalog?.takeIf { it.servers.isNotEmpty() }?.let { catalog ->
        ComposerMcpState(
            servers = catalog.servers,
            selectedIds = selectedMcpIds,
            existingSession = !isDraftTab,
            disabled = !canEdit || outboxSending || submittingDraft,
        )
    }
    val failedText = stringResource(R.string.chat_send_failed)
    val storageFailure = stringResource(R.string.chat_input_not_saved)
    val mentionsFailedText = stringResource(R.string.chat_send_mentions_failed)
    val mcpCatalogErrorText = stringResource(R.string.chat_error_mcp_catalog)
    val mcpConnectionErrorText = stringResource(R.string.chat_error_mcp_connection)
    // Picked attachments wait in the composer and upload when the turn is sent.
    var attachments by remember(id) { mutableStateOf(emptyList<PendingAttachment>()) }
    // Quote cards wait beside them in insertion order, kept on the device with the text draft.
    var quotes by remember(id, scope) { mutableStateOf(if (persistDraft) ComposerDrafts.readQuotes(draftContext, scope, ComposerDrafts.session(id)) else emptyList()) }
    LaunchedEffect(scope, id, quotes, queueEdit) { if (persistDraft && queueEdit == null) ComposerDrafts.writeQuotes(draftContext, scope, ComposerDrafts.session(id), quotes) }
    // The comment sheet: a new quote's snapshot, or the card being edited.
    var quoteEditor by remember(id) { mutableStateOf<QuoteEditing?>(null) }
    val attachLimit = stringResource(R.string.chat_attach_limit)
    val uploadFailed = stringResource(R.string.chat_attach_failed)
    val attachUnreadable = stringResource(R.string.chat_attach_unreadable)
    val snackbar = remember { SnackbarHostState() }
    // Later / Settle / Move to Focus for the conversation, with the Later sheet, the opened
    // sub-conversation question and Undo (shared with Home).
    // The page's row comes from the team layout, so its commands resolve against that list.
    val sessionsNow by androidx.compose.runtime.rememberUpdatedState(context.relatedSessions)
    val statusActions = app.lody.android.home.rememberStatusActions(statusView.takeUnless { context.readOnly }, snackbar, app.lody.android.runtime.StatusViewScope.Team) { sessionsNow }
    val statusRow = context.statusRow
    val statusMenu = statusRow?.takeIf { statusActions != null && it.canManage }?.let { row ->
        val tree = app.lody.android.home.ChatListModel.openedTree(context.relatedSessions, context.parents, row.id)
        val target = app.lody.android.home.StatusTarget(
            row.id, row.tier, tree.map { it.id }, tree.filter { it.status in RunningStatuses }.mapTo(mutableSetOf()) { it.id }, context.pinPlaces,
            visibleOpened = row.children.map { it.id },
            follows = context.follows,
        )
        val defaultPin = row.tier == app.lody.android.runtime.StatusTier.Pinned && !target.inNamedSection
        StatusMenu(
            later = row.canSnooze && !defaultPin,
            settle = row.tier != app.lody.android.runtime.StatusTier.Settled,
            focus = target.canMoveToFocus,
            { statusActions!!.later(target) }, { statusActions!!.settle(target) }, { statusActions!!.focus(target) },
        )
    }
    val forgetFailure = stringResource(R.string.chat_forget_failed)
    val recoverFailure = stringResource(R.string.chat_recover_failed)
    val retryablePendingIds = remember(outboxRecords, creationUnconfirmed) {
        buildSet {
            for (row in outboxRecords) {
                if (row.phase == "failed" || row.needsReconcile || (row.edit != null && row.phase == "unknown")) add(row.turnId)
            }
        }
    }
    var editRecovery by remember(scope, id) { mutableStateOf<SessionOutbox.Record?>(null) }
    editRecovery?.takeIf { saved -> outboxRecords.any { it === saved } }?.let { saved ->
        LodyGlassFormSheet(
            title = stringResource(if (saved.phase == "unknown") R.string.chat_delivery_unknown else R.string.chat_delivery_failed),
            closeLabel = stringResource(R.string.message_close),
            onDismiss = { editRecovery = null },
        ) {
            if (canSend && saved.machineId == session.machineId && !saved.invalidOwner &&
                saved.edit?.readyBlocks(saved, allowUpload = true) != null) {
                LodyFormActionRow(stringResource(R.string.chat_queue_edit_send_new), onClick = {
                    editRecovery = null
                    coroutines.launch {
                        if (!application.sessionOutbox.sendEditAsNew(saved)) snackbar.showSnackbar(recoverFailure)
                    }
                })
            }
            LodyFormActionRow(stringResource(R.string.chat_forget_action), tint = LodyTheme.colors.dangerDefault,
                onClick = { editRecovery = null; forgetId = saved.turnId })
        }
    }
    forgetId?.let { inputId ->
        LodyGlassFormSheet(
            title = stringResource(R.string.chat_forget_title),
            closeLabel = stringResource(R.string.message_close),
            onDismiss = { forgetId = null },
        ) {
            Text(stringResource(R.string.chat_forget_message), Modifier.padding(LodySpacing.lg),
                color = LodyTheme.colors.textPrimary, style = LodyTheme.typography.body)
            LodyFormActionRow(stringResource(R.string.chat_forget_action), tint = LodyTheme.colors.dangerDefault, onClick = {
                forgetId = null
                coroutines.launch {
                    val saved = outboxRecords.firstOrNull { it.turnId == inputId }
                    if (saved != null) {
                        if (!saved.versioned && !saved.pendingOffer) runCatching { repository.forgetPendingInput(scope, id, inputId) }
                        application.sessionOutbox.forget(scope, id, inputId)
                        outgoing = outgoing.filterNot { it.turnId == inputId }
                        forgotten = forgotten + inputId
                        return@launch
                    }
                    try {
                        repository.forgetPendingInput(scope, id, inputId)
                        outgoing = outgoing.filterNot { it.turnId == inputId }
                        forgotten = forgotten + inputId
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { snackbar.showSnackbar(forgetFailure) }
                }
            })
        }
    }

    // A new Tab starts as a local draft ("New chat") and creates its session on first send (matching Web).
    val newTabTitle = stringResource(R.string.chat_new_tab_title)
    var changingTab by remember(id, scope) { mutableStateOf<String?>(null) }
    val tabChangeFailure = stringResource(R.string.chat_tab_change_failed)
    val changeTab: (String, Boolean) -> Unit = { target, closed ->
        if (changingTab == null) {
            val index = context.tabs.indexOfFirst { it.id == target }
            val next = context.tabs.getOrNull(index + 1) ?: context.tabs.getOrNull(index - 1)
            if (isDraftTab && target == id && closed) {
                if (next != null) onSelectTab(next.id) else onBack()
            } else {
                changingTab = target
                coroutines.launch {
                    try {
                        repository.setTabClosed(scope, target, closed)
                        if (!closed && target != id) onSelectTab(target)
                        else if (closed && target == id && next != null) onSelectTab(next.id)
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { snackbar.showSnackbar(tabChangeFailure) }
                    finally { changingTab = null }
                }
            }
        }
    }

    val createTab = {
        val current = context.session
        if (current != null && !current.archived && !context.readOnly && onNewTab != null) {
            val rootId = DirectoryTabs.root(current, context.relatedSessions)
            val owner = context.relatedSessions.firstOrNull { it.id == rootId } ?: current
            if (!owner.archived) {
                val seed = if (!current.cliType.isNullOrBlank() && !current.agentType.isNullOrBlank()) current else owner
                onNewTab(CatalogSession(
                    id = UUID.randomUUID().toString(),
                    machineId = owner.machineId,
                    projectId = owner.projectId,
                    title = newTabTitle,
                    status = "idle",
                    archived = false,
                    pinned = false,
                    createdAt = Instant.now().toString(),
                    branchName = owner.branchName,
                    userId = context.me?.id ?: owner.userId,
                    parentSessionId = rootId,
                    cliType = seed.cliType,
                    agentType = seed.agentType,
                    agentConfigId = seed.agentConfigId,
                ))
            }
        }
    }
    val resources = androidx.compose.ui.platform.LocalResources.current
    val cloudWakeFallback = stringResource(R.string.cloud_machines_compute_wake_failed)
    val wakeSessionCloudMachine: () -> Unit = {
        val mid = session?.machineId
        if (cloudRepo != null && !mid.isNullOrEmpty()) {
            cloudWakeBusy = true
            coroutines.launch {
                try {
                    cloudRepo.wakeManually(scope, mid)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    snackbar.showSnackbar(
                        CloudMachineFormatting.mapOperationError(error, resources, cloudWakeFallback),
                    )
                } finally {
                    cloudWakeBusy = false
                }
            }
        }
    }
    val markdownCopyStrings = remember(resources) { object : MarkdownCopyStrings {
        override val copied = resources.getString(R.string.session_copy_markdown_copied)
        override fun overBudget(thousands: Int) = resources.getString(R.string.session_copy_markdown_over_budget, thousands)
        override fun trimmed(joinedParts: String) = resources.getString(R.string.session_copy_markdown_trimmed, joinedParts)
        override val toolCalls = resources.getString(R.string.session_copy_trim_tool_calls)
        override val thinking = resources.getString(R.string.session_copy_trim_thinking)
        override val terminal = resources.getString(R.string.session_copy_trim_terminal)
        override fun toolResults(count: Int) = resources.getQuantityString(R.plurals.session_copy_trim_tool_results, count, count)
    } }
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0] ?: java.util.Locale.ROOT
    val listJoiner = remember(locale) { android.icu.text.ListFormatter.getInstance(locale) }
    fun copyToClipboard(value: String) {
        (appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(null, value))
    }
    suspend fun copyConversationMarkdown(throughMessageId: String? = null): Boolean {
        return try {
            val participants = members.mapValues { it.value.name }.toMutableMap()
            context.me?.let { participants[it.id] = it.name }
            when (val result = repository.conversationMarkdown(scope, id, participants, resources.getString(R.string.session_copy_markdown_incomplete), throughMessageId)) {
                ConversationMarkdownResult.Empty -> {
                    coroutines.launch { snackbar.showSnackbar(resources.getString(R.string.session_copy_markdown_empty)) }
                    false
                }
                is ConversationMarkdownResult.Ready -> {
                    // The runtime ships the whole transcript when the text alone is over
                    // budget; a clip that size can exceed the binder transaction limit.
                    if (clipboardTextTooLarge(result.markdown)) {
                        coroutines.launch { snackbar.showSnackbar(resources.getString(R.string.chat_diff_copy_too_large)) }
                        false
                    } else {
                        copyToClipboard(result.markdown)
                        val notice = describeMarkdown(result, markdownCopyStrings) { parts -> listJoiner.format(*parts.toTypedArray()) }
                        coroutines.launch { snackbar.showSnackbar(notice) }
                        true
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            coroutines.launch { snackbar.showSnackbar(resources.getString(R.string.session_copy_markdown_failed)) }
            false
        }
    }
    val confirmed = app.lody.android.rememberConfirmedActions(snackbar)
    val messageActions = rememberMessageActions(
        repository = repository,
        scope = scope,
        sessionId = id,
        latestUserTurnId = latestUserTurnId,
        lastMessageStreaming = lastMessageStreaming,
        findMessage = { mid -> latestMessages.get().firstOrNull { it.id == mid } },
        enabled = status == "live" && canSend && liveStatus == null && !hasStreamingAssistant,
        onOpen = onSelectTab,
        onCopyContextMarkdown = { turnId -> copyConversationMarkdown(throughMessageId = turnId) },
        onExplicitSend = { cloudRepo?.ensureAwakeForExplicitAction(scope, session?.machineId) },
        confirmed = confirmed,
    )
    val running = liveStatus != null || pending.any { it.delivery == Delivery.Sending || it.delivery == Delivery.Waiting }
    val queuedBehavior = AppPreferences.queuedMessageBehavior(appContext)
    val foreground = SessionOutbox.Foreground(
        // Roost delivery follows send readiness, which survives a history subscription reconnect.
        live = sendReady,
        busy = liveStatus != null || visibleQueuedMessages.isNotEmpty(),
        streaming = hasStreamingAssistant,
        steerable = liveStatus != null && switchTarget == null && capability?.steer == true,
        queuedBehavior = queuedBehavior,
        activeTurnId = runningTurn,
    )
    LaunchedEffect(scope, id, foreground) {
        application.sessionOutbox.setForeground(scope, id, foreground)
    }
    DisposableEffect(scope, id) { onDispose { application.sessionOutbox.leaveForeground(scope, id) } }
    val replyTiming = remember(timingMessages, outboxRecord, acceptedPendingReply, connectionClosedOrDraft) {
        if (connectionClosedOrDraft) null
        else pendingReplyTiming(timingMessages, outboxRecord, acceptedPendingReply)
    }
    val windowAnchorMs = remember(timingMessages, runningTurn, outboxRecord, acceptedPendingReply, connectionClosedOrDraft) {
        if (connectionClosedOrDraft) null
        else pendingReplyWindowAnchorMs(timingMessages, runningTurn, outboxRecord, acceptedPendingReply)
    }
    // Expire even if neither the outbox nor the history emits again. Reopening
    // the conversation uses the same persisted timestamp, never a fresh window.
    var replyExpired by remember(id, scope, windowAnchorMs) {
        mutableStateOf(pendingReplyRemainingMs(windowAnchorMs, System.currentTimeMillis()) == 0L)
    }
    LaunchedEffect(id, scope, windowAnchorMs) {
        if (!replyExpired) {
            delay(pendingReplyRemainingMs(windowAnchorMs, System.currentTimeMillis()))
            replyExpired = true
        }
    }
    LaunchedEffect(outboxRecord, timingMessages, runningTurn, liveStatus, replyExpired) {
        val busyNow = liveStatus != null
        val next = captureAcceptedPendingReply(outboxRecord, acceptedPendingReply, busyNow)
        val current = next ?: return@LaunchedEffect
        val retainForPendingOrStreaming =
            !replyExpired && (
                pendingReplyTiming(timingMessages, outboxRecord, current) != null ||
                    optimisticLiveAssistantTurnId(
                        messages = timingMessages,
                        runningTurnId = runningTurn,
                        hasLiveStatus = busyNow,
                        outbox = outboxRecord,
                        accepted = current,
                        replyExpired = false,
                    ) != null
                )
        if (busyNow && !current.sawBusy) {
            acceptedPendingReply = current.copy(sawBusy = true)
        } else if ((current.sawBusy && !busyNow && outboxRecord?.turnId != current.turnId) ||
            (!retainForPendingOrStreaming && (outboxRecord?.turnId != current.turnId || !replyExpired))
        ) {
            acceptedPendingReply = null
        } else if (next !== acceptedPendingReply) {
            acceptedPendingReply = next
        }
    }
    val pendingReplyStartMs = replyTiming?.startedAtMs.takeUnless { replyExpired }
    val optimisticLiveTurnId = remember(
        timingMessages, runningTurn, liveStatus, outboxRecord, acceptedPendingReply, replyExpired, connectionClosedOrDraft,
    ) {
        if (connectionClosedOrDraft || liveStatus != null) null
        else optimisticLiveAssistantTurnId(
            messages = timingMessages,
            runningTurnId = runningTurn,
            hasLiveStatus = false,
            outbox = outboxRecord,
            accepted = acceptedPendingReply,
            replyExpired = replyExpired,
        )
    }
    LaunchedEffect(scope, id) {
        var lastScrolledTurnId: String? = null
        application.sessionOutbox.dispatches.collect { dispatched ->
            if (dispatched.scope == scope && dispatched.sessionId == id &&
                dispatched.scrollsToLatest && lastScrolledTurnId != dispatched.turnId
            ) {
                lastScrolledTurnId = dispatched.turnId
                scrollToLatest++
            }
        }
    }
    // The failure a Retry turn was sent for; it stays "Retrying" until a later turn supersedes it.
    var retriedFailure by remember(scope, id) { mutableStateOf<String?>(null) }
    LaunchedEffect(scope, id) {
        application.sessionOutbox.failures.collect { failure ->
            if (failure.scope != scope || failure.sessionId != id) return@collect
            // A Retry turn that was not sent leaves its failure retryable again.
            retriedFailure = null
            suspend fun handBack() {
                val empty = prompt.isEmpty() && attachments.isEmpty() && quotes.isEmpty()
                if (!empty) return
                val rec = failure.record
                if (rec.plan != null || rec.versioned || rec.attachmentBlocks.isNotEmpty()) return
                // Only transfer a complete, editable draft. A restored picker grant may have expired.
                val restorable = if (rec.files.isEmpty()) emptyList() else withContext(Dispatchers.IO) {
                    rec.files.filter { file -> SessionAttachmentUploads.readable(appContext.contentResolver, file.uri) }
                }
                // The check above can be stale by the time the reads return: a new draft wins.
                if (prompt.isNotEmpty() || attachments.isNotEmpty() || quotes.isNotEmpty()) return
                if (restorable.size != rec.files.size || restorable.size < rec.previews.size) return
                prompt = rec.text
                field = androidx.compose.ui.text.input.TextFieldValue(rec.text, androidx.compose.ui.text.TextRange(rec.text.length))
                attachments = restorable
                quotes = rec.quotes
                application.sessionOutbox.forget(scope, id, rec.turnId)
            }
            if (failure.uploadFailed) {
                handBack()
                snackbar.showSnackbar(uploadFailed)
                return@collect
            }
            // A failed creation keeps its record (and notice) so Retry can open the session again;
            // once the session exists its refused first turn follows the ordinary failure rules.
            val creationFailure = failure.record.creation != null
            val quota = quotaFailure(failure.reason)
            if (!creationFailure && (quota != null || failure.record.quotes.isNotEmpty())) handBack()
            // A definite reference failure keeps the turn for Retry, which resolves the original
            // tokens again with the same input id, attachments, quotes and turn configuration.
            val reasonText = quota?.let { appContext.getString(it) } ?: when (failure.reason) {
                "storage_quota_exceeded" -> storageFailure
                "mention_expansion_failed" -> mentionsFailedText
                "mcp_catalog_unavailable" -> mcpCatalogErrorText
                "mcp_connection_missing" -> mcpConnectionErrorText
                else -> failedText
            }
            snackbar.showSnackbar(reasonText)
        }
    }
    val isPlaintextWorkspace = remember(scope, accountState) {
        runCatching { application.account.requirePlaintext(scope) }.isSuccess
    }
    val promptSuggestion by remember(application, scope, session?.machineId, id, isPlaintextWorkspace, isDraftTab, canEdit) {
        val machineId = session?.machineId
        if (!isPlaintextWorkspace || isDraftTab || !canEdit || machineId.isNullOrBlank()) {
            kotlinx.coroutines.flow.flowOf(null)
        } else {
            application.promptSuggestions.observe(scope, machineId, id)
        }
    }.collectAsState(initial = null)
    val displayedChat by rememberUpdatedState(scope to id)
    fun sendText(
        text: String,
        files: List<PendingAttachment>,
        cards: List<MessageQuoteCard>,
        draftStillEditable: () -> Boolean = { false },
        plan: CodexPlanTarget? = null,
        onAccepted: () -> Unit = {},
    ) {
        if (!canSend || (text.isEmpty() && files.isEmpty() && cards.isEmpty()) || session == null) return
        val turnId = UUID.randomUUID().toString()
        val (shownText, shownRefs) = mentions.shown(text)
        if (isDraftTab && onSubmitDraftTab != null) {
            val agentConfigId = resolvedAgentConfigId ?: return
            val parentId = session.parentSessionId ?: return
            cloudRepo?.ensureAwakeForExplicitAction(scope, session.machineId)
            val baseRequest = CreateRequest(
                sessionId = id, turnId = turnId, projectId = session.projectId, machineId = session.machineId,
                agentConfigId = agentConfigId, text = text, branch = null, worktree = false,
                modelId = composerConfig.edits.model.valueOrNull,
                modeId = composerConfig.edits.modeId,
                effort = composerConfig.edits.effort.valueOrNull,
                agentRoleId = activeRole?.role?.id,
                configOptionValues = composerConfig.edits.editedOptions,
                displayText = shownText, displayReferences = shownRefs,
                parentSessionId = parentId,
                mcpServerIds = sendMcpServerIds,
                // An attachment-only first turn has no text; the Tab keeps its own "New chat" title.
                title = newTabTitle.takeIf { text.isBlank() },
                // The outbox sends this first turn after creating the Tab's session.
                cliType = session.cliType,
                agentType = session.agentType,
                reasoningEffortConfigId = capability?.reasoningEffortConfigId,
            )
            if (files.isEmpty()) {
                onAccepted()
                onSubmitDraftTab(baseRequest)
            } else {
                submittingDraft = true
                coroutines.launch {
                    val blocks = try {
                        application.attachments.upload(scope, id, files)
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) {
                        submittingDraft = false
                        snackbar.showSnackbar(uploadFailed)
                        return@launch
                    }
                    submittingDraft = false
                    onAccepted()
                    onSubmitDraftTab(baseRequest.copy(attachments = blocks, previews = files.map { it.preview() }))
                }
            }
            return
        }
        // Pictures keep their picked bytes so the waiting bubble draws them before upload ends.
        val shown = files.map { it.preview() }
        val destination = turnSession ?: return
        cloudRepo?.ensureAwakeForExplicitAction(scope, session.machineId)
        val sendConfig = composerConfig.buildSendConfig(pendingOverride, capability, executePlan = plan != null)
        val submittedConfig = composerConfig
        application.sessionOutbox.submit(
            SessionOutbox.Record(
                scope = scope,
                sessionId = id,
                turnId = turnId,
                text = text,
                shownText = shownText,
                shownReferences = shownRefs,
                quotes = cards,
                files = files,
                previews = shown,
                at = Instant.now().toString(),
                machineId = session.machineId,
                cliType = destination.cliType!!,
                agentType = destination.agentType!!,
                resume = destination.resume,
                switchAgent = switchTarget != null,
                runConfig = sendConfig,
                role = SessionRoles.send(roles != null, activeRole, composerConfig.pickedRole, durableRole),
                agentConfigId = destination.agentConfigId,
                mcpServerIds = sendMcpServerIds,
                persist = persistDraft,
                plan = plan,
                guide = plan == null && foreground.guideTarget != null,
                steerTarget = foreground.guideTarget.takeIf { plan == null },
                queuedAtSubmit = plan == null && foreground.enqueueAtSubmit,
            ),
            draftStillEditable = draftStillEditable,
        ) {
            if (!coroutines.isActive || displayedChat != (scope to id)) return@submit
            if (plan == null) promptSuggestion?.let { answered ->
                application.promptSuggestions.markAnswered(scope, session.machineId, id, answered)
            }
            if (composerConfig === submittedConfig) composerConfig = submittedConfig.onSubmitted()
            onAccepted()
        }
    }
    // Failure rows (iOS `ChatErrorCell`): Retry continues the latest recoverable failure with
    // one new turn through the ordinary send path; Sign in opens the machine's sign-in flow.
    val retryReady = canSend && !running && session != null
    val signInSession = session?.takeIf { machineOnline == true && !it.archived && ChatFailures.canAuthenticate(it.cliType, it.agentType, it.agentConfigId, context.machineCapabilities) }
    var signingIn by remember(scope, id) { mutableStateOf<app.lody.android.runtime.ProviderDetail?>(null) }
    val providerService = remember(application) { app.lody.android.home.RuntimeAgentProviderService(application.runtimeOwner) }
    val signInFailed = stringResource(R.string.settings_agent_auth_failed)
    val currentRetryFailure = retryFailure
    val failureActions = FailureActions(
        retryItemId = currentRetryFailure?.itemId,
        retryEnabled = retryReady,
        retrying = currentRetryFailure != null && retriedFailure == currentRetryFailure.itemId,
        retry = {
            val failure = currentRetryFailure
            if (failure != null && retryReady && retriedFailure != failure.itemId) {
                retriedFailure = failure.itemId
                sendText(if (failure.reason == "acp_provider_overloaded") ChatFailures.CapacityContinuation else ChatFailures.ErrorContinuation, emptyList(), emptyList())
            }
        },
        signIn = signInSession?.let { target -> {
            coroutines.launch {
                try { signingIn = providerService.detail(scope, target.machineId, target.agentConfigId!!) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { snackbar.showSnackbar(signInFailed) }
            }
            Unit
        } },
    )
    signingIn?.let { detail ->
        val target = signInSession
        if (target?.agentConfigId != null) {
            val flow = app.lody.android.home.rememberProviderAuth(providerService, scope, target.machineId, target.agentConfigId, detail, enabled = true)
            app.lody.android.home.ProviderAuthenticationSheet(flow, detail, enabled = true) { signingIn = null }
        }
    }
    val codexPlanExecutePrompt = stringResource(R.string.chat_proposed_plan_execute_prompt)
    val codexPlanDecisionActions = buildCodexPlanDecisionActions(
        holders = decisionHolders,
        enabled = canSend && status == "live" && !running &&
            session?.agentType == "codex" && session.status == "idle" &&
            !isDraftTab && !context.readOnly && retriedFailure == null,
        records = outboxRecords,
        submit = { plan -> sendText(codexPlanExecutePrompt, emptyList(), emptyList(), plan = plan) },
        retry = { turnId -> application.sessionOutbox.retry(scope, id, turnId) },
    )
    // Native has no schedule subscription: edit proposals read their schedule again on return.
    var proposalReads by remember(scope, id) { mutableIntStateOf(0) }
    androidx.lifecycle.compose.LifecycleResumeEffect(scope, id) {
        proposalReads++
        onPauseOrDispose { }
    }
    val quoteTooLong = stringResource(R.string.quote_too_long)
    val quoteUpgrade = stringResource(R.string.quote_upgrade)
    val quotesSupported = MessageQuotes.supported(context.machineCapabilities)
    val send = {
        // Role labels ("🧪 Reviewer") go out as their tokens (`@role:<id>`), which expand at send.
        val text = mentions.resolve(prompt.trim())
        // Quotes are never sent as plain text to a computer that cannot read them: the draft stays.
        if (quotes.isNotEmpty() && !quotesSupported) coroutines.launch { snackbar.showSnackbar(quoteUpgrade) }
        else if (canSend && (text.isNotEmpty() || attachments.isNotEmpty() || quotes.isNotEmpty())) {
            val submittedPrompt = prompt
            val submittedFiles = attachments
            val submittedQuotes = quotes
            val stillEditing = {
                coroutines.isActive && displayedChat == (scope to id) && queueEdit == null &&
                    prompt == submittedPrompt && attachments === submittedFiles && quotes === submittedQuotes
            }
            sendText(text, submittedFiles, submittedQuotes, stillEditing) {
                if (!stillEditing()) return@sendText
                prompt = ""
                attachments = emptyList()
                quotes = emptyList()
                dismissKeyboard()
            }
        }
        Unit
    }
    // Quote (the transcript's selection menu): a non-empty passage of at most 50,000 characters
    // opens the comment sheet, on a computer that reads quotes.
    val quotePassage: (String) -> Unit = { passage ->
        val snapshot = passage.trim()
        when {
            snapshot.isEmpty() -> Unit
            snapshot.length > MessageQuotes.MAX_CHARS -> { coroutines.launch { snackbar.showSnackbar(quoteTooLong) } }
            !quotesSupported -> { coroutines.launch { snackbar.showSnackbar(quoteUpgrade) } }
            else -> { quoteEditor = QuoteEditing(null, snapshot, "") }
        }
        Unit
    }
    val currentQuotePassage by rememberUpdatedState(quotePassage)
    val quoter = remember { { passage: String -> currentQuotePassage(passage) } }
    // Web's limits: at most 8 images and 8 files per turn; extra picks are dropped with a notice.
    // Only a plaintext composer keeps picked pictures on disk for its waiting bubble (iOS temp copy).
    val attachmentImports = remember(appContext, persistDraft) {
        if (persistDraft) SessionAttachmentUploads.importsDir(appContext) else null
    }
    val addAttachments: (List<PendingAttachment>, Boolean) -> Unit = { picked, unreadable ->
        val oversized = picked.filter(SessionAttachmentUploads::oversized)
        val merged = attachments + (picked - oversized.toSet())
        val kept = merged.filter { it.image }.take(8) + merged.filter { !it.image }.take(8)
        val keptIds = kept.mapTo(mutableSetOf()) { it.id }
        val dropped = picked.filterNot { it.id in keptIds }
        attachmentImports?.let { dir -> coroutines.launch(Dispatchers.IO) { SessionAttachmentUploads.discard(dropped, dir) } }
        attachments = merged.filter { it in kept }
        if (oversized.isNotEmpty()) coroutines.launch { snackbar.showSnackbar(appContext.getString(R.string.chat_attach_too_large, SessionAttachmentUploads.FILE_LIMIT_MB, oversized.first().name)) }
        else if (kept.size < merged.size) coroutines.launch { snackbar.showSnackbar(attachLimit) }
        else if (unreadable) coroutines.launch { snackbar.showSnackbar(attachUnreadable) }
    }
    // @ references (iOS `ChatMentionPanel`, Notion-style): every category is read once the
    // conversation is live (or from its parent session for a local draft Tab, keeping the
    // draft's selected provider so `/` commands match the chosen agent).
    val mentionSession = if (isDraftTab && session != null) {
        val parent = context.relatedSessions.firstOrNull { it.id == session.parentSessionId }
        parent?.copy(cliType = session.cliType, agentType = session.agentType, agentConfigId = session.agentConfigId) ?: session
    } else session
    var mentionReload by remember(scope, id) { mutableIntStateOf(0) }
    OnForegroundReturn {
        if (!mentions.allComplete) mentionReload += 1
    }
    LaunchedEffect(scope, id, status == "live" || isDraftTab, mentionSession?.id, mentionSession?.cliType, mentionSession?.agentType, mentionReload) {
        if (mentionSession == null || (status != "live" && !isDraftTab)) return@LaunchedEffect
        mentions.load(scope) { category -> repository.mentions(scope, category, mentionSession) }
    }
    val resolver = appContext.contentResolver
    val pickAttachments: (List<android.net.Uri>, Boolean) -> Unit = { uris, image ->
        if (uris.isNotEmpty()) {
            coroutines.launch {
                val picked = withContext(Dispatchers.IO) {
                    val described = mutableListOf<PendingAttachment>()
                    for (uri in uris) {
                        try {
                            SessionAttachmentUploads.describe(resolver, uri, image = image, imports = attachmentImports)?.let(described::add)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                        }
                    }
                    described
                }
                addAttachments(picked, picked.size < uris.size)
            }
        }
    }
    val photoPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia(8),
    ) { uris -> pickAttachments(uris, true) }
    val filePicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris -> pickAttachments(uris, false) }
    // Stop the running turn (web's composer stop button); one request at a time, never retried.
    var stopping by remember(id) { mutableStateOf(false) }
    val stopFailed = stringResource(R.string.chat_stop_failed)
    val stopHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val stop = {
        val activeTurn = runningTurn
        if (activeTurn != null && session != null && controlReady && !stopping) {
            stopping = true
            stopHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick)
            coroutines.launch {
                try { repository.stop(scope, id, session.machineId, activeTurn) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { snackbar.showSnackbar(stopFailed) }
                finally { stopping = false }
            }
        }
        Unit
    }
    val composerFocusRequester = remember(id) { androidx.compose.ui.focus.FocusRequester() }
    // Message queue management (Web `MessageQueueDisplay` + composer edit; iOS `SessionController+Queue`).
    val canMutateQueue = canEdit && (sendReady || controlReady) && !isDraftTab && !context.readOnly
    val queueEditEmptyText = stringResource(R.string.chat_queue_edit_empty)
    val queueEditTargetGone = stringResource(R.string.chat_queue_edit_target_gone)
    val queueEditTargetGoneDraft = stringResource(R.string.chat_queue_edit_target_gone_draft)
    val queueEditFailed = stringResource(R.string.chat_queue_edit_failed)
    val queueRemoveFailed = stringResource(R.string.chat_queue_remove_failed)
    val queueReorderFailed = stringResource(R.string.chat_queue_reorder_failed)
    val queueSendFailed = stringResource(R.string.chat_queue_send_failed)
    val queueSteerFailed = stringResource(R.string.chat_queue_steer_failed)

    fun restoreStashedRunConfig(stash: ComposerRunConfigStash) {
        composerConfig = composerConfig.restoreFromQueueEdit(stash)
    }

    fun restoreStashedComposer(edit: QueueEditState) {
        prompt = edit.stashedPrompt.text
        field = edit.stashedPrompt
        attachments = edit.stashedAttachments
        quotes = edit.stashedQuotes
        restoreStashedRunConfig(edit.stashedRunConfig)
    }

    val awaitPendingQueueRemovals: suspend () -> Unit = {
        while (true) {
            val job = queueRemovalJob ?: break
            if (!job.isActive) break
            job.join()
        }
    }

    val cancelQueueEdit: () -> Unit = cancel@{
        val edit = queueEdit ?: return@cancel
        if (edit.saving) return@cancel
        queueEdit = null
        restoreStashedComposer(edit)
        coroutines.launch {
            try {
                awaitPendingQueueRemovals()
                repository.manageQueue(
                    scope,
                    org.json.JSONObject()
                        .put("action", "unlock")
                        .put("sessionId", id)
                        .put("itemId", edit.cid),
                )
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { }
        }
    }
    BackHandler(enabled = queueEdit != null) { cancelQueueEdit() }

    // Visibility-bound 60s lease renewal (5-min server lease; paused while backgrounded).
    var queueLeaseResumed by remember(scope, id) { mutableStateOf(false) }
    androidx.lifecycle.compose.LifecycleResumeEffect(scope, id) {
        queueLeaseResumed = true
        onPauseOrDispose { queueLeaseResumed = false }
    }
    LaunchedEffect(scope, id, queueEdit?.cid, queueLeaseResumed) {
        val cid = queueEdit?.cid ?: return@LaunchedEffect
        if (!queueLeaseResumed) return@LaunchedEffect
        while (true) {
            delay(60_000L)
            try {
                awaitPendingQueueRemovals()
                if (queueEdit?.cid != cid || queueEdit?.saving == true) continue
                repository.manageQueue(
                    scope,
                    org.json.JSONObject()
                        .put("action", "lock")
                        .put("sessionId", id)
                        .put("itemId", cid),
                )
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { }
        }
    }

    // Reconcile vanished queue row while editing: keep edited content in composer as ordinary draft.
    LaunchedEffect(sendReady || controlReady, queuedMessages, queueEdit?.cid, queueEdit?.saving) {
        val edit = queueEdit ?: return@LaunchedEffect
        if (!(sendReady || controlReady) || edit.saving) return@LaunchedEffect
        val stillPresent = queuedMessages.any { it.matchesQueueVersion(edit.cid, edit.id) }
        if (!stillPresent) {
            restoreStashedRunConfig(edit.stashedRunConfig)
            queueEdit = null
            snackbar.showSnackbar(queueEditTargetGoneDraft)
        }
    }

    val currentQueuedMessages by rememberUpdatedState(queuedMessages)
    suspend fun removeQueuedItem(cid: String, turnId: String): Boolean {
        val removed = confirmedQueueRemoval {
            repository.manageQueue(
                scope,
                org.json.JSONObject()
                    .put("action", "remove")
                    .put("sessionId", id)
                    .put("itemId", cid),
            ).state
        }
        if (removed) {
            application.sessionOutbox.forgetQueued(scope, id, turnId, cid)
            optimisticQueueRemovals = if (currentQueuedMessages.any { it.matchesQueueVersion(cid, turnId) }) {
                optimisticQueueRemovals + (cid to (turnId to true))
            } else {
                optimisticQueueRemovals - cid
            }
        }
        return removed
    }

    val currentEdit by rememberUpdatedState(queueEdit)
    val mutationAllowed by rememberUpdatedState(canMutateQueue)
    val queueEditDeleteAllowed = canDeleteQueueEdit(
        edit = queueEdit,
        visibleQueuedMessages = visibleQueuedMessages,
        canMutateQueue = canMutateQueue,
        queueBusy = queueBusy,
        sending = outboxSending,
        stopping = stopping,
    )
    val currentQueueEditDeleteAllowed by rememberUpdatedState(queueEditDeleteAllowed)
    val deleteQueueEdit: (QueueEditState) -> Unit = delete@{ edit ->
        if (!currentQueueEditDeleteAllowed || queueBusy || edit.saving || queueEdit !== edit) return@delete
        val pending = edit.copy(saving = true)
        queueEdit = pending
        queueBusy = true
        coroutines.launch {
            try {
                awaitPendingQueueRemovals()
                if (queueEdit !== pending || currentEdit?.original !== edit.original) return@launch
                val removed = mutationAllowed && removeQueuedItem(edit.cid, edit.id)
                if (queueEdit !== pending || currentEdit?.original !== edit.original) return@launch
                if (removed) {
                    restoreStashedComposer(edit)
                    queueEdit = null
                } else {
                    coroutines.launch { snackbar.showSnackbar(queueRemoveFailed) }
                }
            } finally {
                if (queueEdit === pending) queueEdit = edit
                queueBusy = false
            }
        }
    }

    val saveQueueEdit: () -> Unit = save@{
        val edit = queueEdit ?: return@save
        if (edit.saving) return@save
        val resolvedText = mentions.resolve(prompt.trim())
        if (quotes.isNotEmpty() && !quotesSupported) {
            coroutines.launch { snackbar.showSnackbar(quoteUpgrade) }
            return@save
        }
        if (resolvedText.isEmpty() && edit.keptAttachments.isEmpty() && attachments.isEmpty() && quotes.isEmpty()) {
            coroutines.launch { snackbar.showSnackbar(queueEditEmptyText) }
            return@save
        }
        val currentRoleId = activeRole?.role?.id
        val configChanged =
            modelId != edit.initialModelId ||
                effort != edit.initialEffort ||
                modeId != edit.initialModeId ||
                optionValues != edit.initialOptionValues ||
                currentRoleId != edit.initialRoleId
        val quotesChanged =
            quotes.map { it.snapshot to it.comment } != edit.original.quotes.map { it.text to it.comment }
        val keptUnchanged =
            edit.keptAttachments.map { it.editId } == edit.original.attachments.map { it.editId }
        val textUnchanged = resolvedText == edit.original.editText.trim()
        if (textUnchanged && keptUnchanged && attachments.isEmpty() && !quotesChanged && !configChanged) {
            cancelQueueEdit()
            return@save
        }
        val newFiles = attachments
        val currentQuotes = quotes
        val currentKept = edit.keptAttachments
        val currentModel = modelId
        val currentEffort = effort
        val currentMode = modeId
        val currentOptions = optionValues
        val effortConfigId = capability?.reasoningEffortConfigId
        val savingEdit = edit.copy(saving = true)
        queueEdit = savingEdit
        val versioned = edit.cid.startsWith("qr1:")
        val operationId = java.util.UUID.randomUUID().toString()
        coroutines.launch {
            val uploadedBlocks = if (versioned || newFiles.isEmpty()) emptyList() else try {
                application.attachments.upload(scope, id, newFiles)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                queueEdit = queueEdit?.copy(saving = false)
                snackbar.showSnackbar(uploadFailed)
                return@launch
            }
            val payload = org.json.JSONObject().apply {
                put("action", "save")
                put("sessionId", id)
                put("itemId", edit.cid)
                if (versioned) put("queueOperationId", operationId)
                if (meName.isNotBlank()) put("userName", meName)
                put("text", resolvedText)
                put(
                    "quotes",
                    org.json.JSONArray(
                        currentQuotes.map { q ->
                            org.json.JSONObject()
                                .put("id", q.id)
                                .put("text", q.snapshot)
                                .put("comment", q.comment)
                        },
                    ),
                )
                put("retainedIds", org.json.JSONArray(currentKept.map { it.editId }))
                put("attachmentBlocks", org.json.JSONArray(uploadedBlocks))
                put("configChanged", configChanged)
                if (configChanged) {
                    put("modelId", org.json.JSONObject().put("value", currentModel ?: org.json.JSONObject.NULL))
                    put("reasoningEffort", org.json.JSONObject().put("value", currentEffort ?: org.json.JSONObject.NULL))
                    if (currentMode != null) put("modeId", currentMode)
                    put("agentRoleId", org.json.JSONObject().put("value", currentRoleId ?: org.json.JSONObject.NULL))
                    val optJson = org.json.JSONObject()
                    for ((k, v) in currentOptions) {
                        if (v is Boolean || v is String) optJson.put(k, v)
                    }
                    put("configOptionValues", optJson)
                    if (effortConfigId != null) put("reasoningEffortConfigId", effortConfigId)
                }
            }
            if (versioned) {
                val owner = session
                val kept = currentKept.mapNotNull { it.savedReference }
                if (!persistDraft || owner?.cliType == null || owner.agentType == null ||
                    owner.machineId.isBlank() || edit.original.userId != scope.accountId ||
                    edit.original.revision != edit.cid.removePrefix("qr1:") || kept.size != currentKept.size) {
                    if (queueEdit === savingEdit) queueEdit = edit
                    snackbar.showSnackbar(queueEditFailed)
                    return@launch
                }
                val draft = SessionOutbox.Record(
                    scope, id, operationId, resolvedText, resolvedText, emptyList(), currentQuotes, newFiles,
                    currentKept.map { MessageAttachment(it.displayName, it.type == "image") } + newFiles.map { it.preview() },
                    at = Instant.now().toString(), machineId = owner.machineId,
                    cliType = owner.cliType, agentType = owner.agentType, resume = owner.resume,
                    role = SessionRoles.send(roles != null, activeRole, composerConfig.pickedRole, durableRole),
                    agentConfigId = owner.agentConfigId,
                    runConfig = composerConfig.buildSendConfig(pendingOverride, capability),
                    persist = true, phase = "editing",
                    edit = SessionOutbox.QueueEdit(edit.id, edit.cid, payload.toString(), kept),
                )
                queueBusy = true
                try {
                    val result = application.sessionOutbox.saveQueuedEdit(draft, onStored = {
                        if (queueEdit === savingEdit) {
                            queueEdit = null
                            restoreStashedComposer(edit)
                        }
                    }) { request ->
                        awaitPendingQueueRemovals()
                        repository.manageQueue(scope, request)
                    }
                    if (result.state != "ok") {
                        if (queueEdit === savingEdit) queueEdit = edit
                        val failure = when {
                            result.reason == "storage_quota_exceeded" -> storageFailure
                            result.state == "unknown" -> recoverFailure
                            else -> queueEditFailed
                        }
                        coroutines.launch { snackbar.showSnackbar(failure) }
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    if (queueEdit === savingEdit) queueEdit = edit
                    coroutines.launch { snackbar.showSnackbar(recoverFailure) }
                } finally {
                    queueBusy = false
                }
                return@launch
            }
            try {
                awaitPendingQueueRemovals()
                val result = repository.manageQueue(scope, payload)
                when (result.state) {
                    "ok" -> {
                        queueEdit = null
                        restoreStashedComposer(edit)
                    }
                    "gone" -> {
                        restoreStashedRunConfig(edit.stashedRunConfig)
                        queueEdit = null
                        snackbar.showSnackbar(queueEditTargetGoneDraft)
                    }
                    else -> {
                        queueEdit = queueEdit?.copy(saving = false)
                        snackbar.showSnackbar(if (result.reason == "empty") queueEditEmptyText else queueEditFailed)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                queueEdit = queueEdit?.copy(saving = false)
                snackbar.showSnackbar(queueEditFailed)
            }
        }
    }

    val handleQueueAction: (QueueRowAction) -> Unit = handle@{ action ->
        when (action) {
            QueueRowAction.FocusEdit -> runCatching { composerFocusRequester.requestFocus() }
            is QueueRowAction.Details -> inspectingQueued = action.item
            is QueueRowAction.Edit -> {
                if (!canMutateQueue || queueBusy || queueEdit != null) return@handle
                val item = action.item
                queueBusy = true
                coroutines.launch {
                    try {
                        awaitPendingQueueRemovals()
                        val result = repository.manageQueue(
                            scope,
                            org.json.JSONObject()
                                .put("action", "lock")
                                .put("sessionId", id)
                                .put("itemId", item.cid),
                        )
                        when (result.state) {
                            "ok" -> {
                                val stashedField = field
                                val stashedAttachments = attachments
                                val stashedQuotes = quotes
                                val stash = composerConfig.stashForQueueEdit()
                                val applied = applyQueuedRunConfig(item.runConfig, modelId, effort, modeId, optionValues)
                                val itemRoleId = item.runConfig?.agentRoleId
                                composerConfig = composerConfig.enterQueueEdit(
                                    edits = SessionComposerEdits.fromExplicit(
                                        modelId = applied.first,
                                        effort = applied.second,
                                        modeId = applied.third,
                                        options = applied.fourth,
                                    ),
                                    roleId = itemRoleId,
                                )
                                prompt = item.editText
                                field = androidx.compose.ui.text.input.TextFieldValue(
                                    item.editText,
                                    androidx.compose.ui.text.TextRange(item.editText.length),
                                )
                                attachments = emptyList()
                                quotes = item.quotes.map { MessageQuoteCard(it.id, it.text, it.comment) }
                                queueEdit = QueueEditState(
                                    cid = item.cid,
                                    id = item.id,
                                    position = action.position,
                                    keptAttachments = item.attachments,
                                    original = item,
                                    stashedPrompt = stashedField,
                                    stashedAttachments = stashedAttachments,
                                    stashedQuotes = stashedQuotes,
                                    stashedRunConfig = stash,
                                    initialModelId = applied.first,
                                    initialEffort = applied.second,
                                    initialModeId = applied.third,
                                    initialOptionValues = applied.fourth,
                                    initialRoleId = itemRoleId,
                                )
                                runCatching { composerFocusRequester.requestFocus() }
                            }
                            "gone" -> snackbar.showSnackbar(queueEditTargetGone)
                            else -> snackbar.showSnackbar(queueEditFailed)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        snackbar.showSnackbar(queueEditFailed)
                    } finally {
                        queueBusy = false
                    }
                }
            }
            is QueueRowAction.MoveToTop, is QueueRowAction.MoveUp, is QueueRowAction.MoveDown -> {
                if (!canMutateQueue || queueBusy || queueEdit != null) return@handle
                val item = when (action) {
                    is QueueRowAction.MoveToTop -> action.item
                    is QueueRowAction.MoveUp -> action.item
                    is QueueRowAction.MoveDown -> action.item
                    else -> return@handle
                }
                val expected = visibleQueuedMessages.map { it.cid }
                val cids = expected.toMutableList()
                val idx = cids.indexOf(item.cid)
                if (idx < 0) return@handle
                val targetIdx = when (action) {
                    is QueueRowAction.MoveToTop -> 0
                    is QueueRowAction.MoveUp -> idx - 1
                    is QueueRowAction.MoveDown -> idx + 1
                    else -> idx
                }
                if (targetIdx < 0 || targetIdx >= cids.size || targetIdx == idx) return@handle
                cids.removeAt(idx)
                cids.add(targetIdx, item.cid)
                queueBusy = true
                coroutines.launch {
                    try {
                        awaitPendingQueueRemovals()
                        val result = repository.manageQueue(
                            scope,
                            org.json.JSONObject()
                                .put("action", "reorder")
                                .put("sessionId", id)
                                .apply {
                                    if (expected.any { it.startsWith("qr1:") }) put("expectedIds", org.json.JSONArray(expected))
                                }
                                .put("orderedIds", org.json.JSONArray(cids)),
                        )
                        if (result.state != "ok" && result.state != "gone") {
                            snackbar.showSnackbar(queueReorderFailed)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        snackbar.showSnackbar(queueReorderFailed)
                    } finally {
                        queueBusy = false
                    }
                }
            }
            is QueueRowAction.Remove -> {
                if (!canMutateQueue || queueBusy) return@handle
                val item = action.item
                if (queueEdit?.let { item.matchesQueueVersion(it.cid, it.id) } == true) return@handle
                val alreadyRemoved = optimisticQueueRemovals.any { (cid, entry) -> item.matchesQueueVersion(cid, entry.first) }
                if (alreadyRemoved) return@handle
                optimisticQueueRemovals = optimisticQueueRemovals + (item.cid to (item.id to false))
                pendingQueueRemovalQueue.addLast(item)
                if (queueRemovalJob?.isActive != true) {
                    queueRemovalJob = coroutines.launch {
                        try {
                            while (pendingQueueRemovalQueue.isNotEmpty()) {
                                val next = pendingQueueRemovalQueue.removeFirst()
                                if (!removeQueuedItem(next.cid, next.id)) {
                                    optimisticQueueRemovals = optimisticQueueRemovals - next.cid
                                    coroutines.launch { snackbar.showSnackbar(queueRemoveFailed) }
                                }
                            }
                        } finally {
                            queueRemovalJob = null
                        }
                    }
                }
            }
            is QueueRowAction.SendNow -> {
                if (!canMutateQueue || queueBusy) return@handle
                val machineId = session?.machineId ?: return@handle
                cloudRepo?.ensureAwakeForExplicitAction(scope, machineId)
                val item = action.item
                queueBusy = true
                coroutines.launch {
                    try {
                        awaitPendingQueueRemovals()
                        val payload = org.json.JSONObject()
                            .put("action", "send")
                            .put("sessionId", id)
                            .put("machineId", machineId)
                            .put("itemId", item.cid)
                        if (meName.isNotBlank()) payload.put("userName", meName)
                        val state = application.sessionOutbox.moveQueuedInput(scope, id, machineId, item, persistDraft) { source ->
                            repository.manageQueue(scope, payload.withQueueSource(source)).state
                        }
                        if (state == "ok" || state == "gone") {
                            if (!item.cid.startsWith("qr1:")) application.sessionOutbox.forgetQueued(scope, id, item.id, item.cid)
                        } else {
                            snackbar.showSnackbar(queueSendFailed)
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        snackbar.showSnackbar(queueSendFailed)
                    } finally {
                        queueBusy = false
                    }
                }
            }
            is QueueRowAction.Steer -> {
                if (!controlReady || !canMutateQueue || queueBusy || stopping) return@handle
                val turnId = runningTurn ?: return@handle
                val interrupt = action.interruptTurnId != null
                if (interrupt && action.interruptTurnId != turnId) return@handle
                if (!interrupt && (liveStatus == null || capability?.steer != true || switchTarget != null)) return@handle
                val machineId = session?.machineId ?: return@handle
                cloudRepo?.ensureAwakeForExplicitAction(scope, machineId)
                val item = action.item
                val failure = if (interrupt) queueSendFailed else queueSteerFailed
                queueBusy = true
                if (interrupt) steeringQueueId = item.id
                coroutines.launch {
                    try {
                        awaitPendingQueueRemovals()
                        if (turnId != runningTurn || !controlReady) return@launch
                        val state = application.sessionOutbox.moveQueuedInput(
                            scope, id, machineId, item, persistDraft, turnId, interrupt,
                        ) { source ->
                            if (turnId != runningTurn || !controlReady) "not_applied"
                            else repository.steer(
                                scope = scope, sessionId = id, machineId = machineId, turnId = turnId,
                                messageId = item.id, interrupt = interrupt, source = source,
                            ).state
                        }
                        if (state == "applied" || state == "waiting") {
                            if (!item.cid.startsWith("qr1:")) application.sessionOutbox.forgetQueued(scope, id, item.id, item.cid)
                        } else {
                            coroutines.launch { snackbar.showSnackbar(failure) }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        coroutines.launch { snackbar.showSnackbar(failure) }
                    } finally {
                        if (steeringQueueId == item.id) steeringQueueId = null
                        queueBusy = false
                    }
                }
            }
        }
    }
    val prUpdates = remember(scope, id) { SessionPullRequestUpdates() }
    // Bumped when a merge state read after Ready for review lands, so the bar recomposes.
    var mergeObserved by remember(scope, id) { mutableIntStateOf(0) }
    val hasRelations = remember(id, context.relatedSessions) { SessionRelations.rows(id, context.relatedSessions).isNotEmpty() }
    val automationSupported = isPlaintextWorkspace &&
        !isDraftTab &&
        context.session?.archived != true &&
        context.session?.isTabClosed != true &&
        !creationUnconfirmed &&
        (context.machineCapabilities["remoteAutomationControl"] ?: 0) >= 1
    val autoDeliveryStatus = if (!isDraftTab && context.session?.archived != true && context.session?.isTabClosed != true) {
        context.session?.autoDelivery
    } else null
    val automationController = remember(repository, coroutines, snackbar, resources) {
        SessionAutomationController(
            scope = coroutines,
            call = repository::sessionAutomation,
            resumeCollaborationCall = { s, sid -> repository.setCollaborationStopped(s, sid, false) },
            onError = { resId -> confirmed.report(resources.getString(resId)) },
            writes = (appContext as? app.lody.android.LodyApplication)?.applicationScope ?: coroutines,
        )
    }
    val automationLifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(automationController, automationLifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_START -> automationController.setForeground(true)
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> automationController.setForeground(false)
                else -> Unit
            }
        }
        automationLifecycle.lifecycle.addObserver(observer)
        if (automationLifecycle.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
            automationController.setForeground(true)
        }
        onDispose {
            automationLifecycle.lifecycle.removeObserver(observer)
            automationController.close()
        }
    }
    SideEffect {
        automationController.sync(scope, id, automationSupported, autoDeliveryStatus)
    }
    val automationState by automationController.state.collectAsState()
    val canAutoDeliverFromBar = automationState.canAutoDeliverFromBar(automationSupported, context.readOnly)
    val bar = session?.takeUnless { isDraftTab || (isBotConversation && context.repository.isEmpty()) }?.let {
        mergeObserved // read so a landed merge state recomposes the bar
        SessionInfoBar.of(prUpdates.apply(it), context.repository, busy = running || !canSend, canAutoDeliver = canAutoDeliverFromBar)
    }
    // Merge / Ready for review go straight to GitHub, one at a time, never retried.
    // The PR whose merge method sheet is open: the bar's PR or one opened from a link.
    var mergeTarget by remember(id) { mutableStateOf<CatalogPullRequest?>(null) }
    // A project PR opened from a link in the transcript, shown in the PR panel.
    var linkedPullRequest by remember(id) { mutableStateOf<PullRequestLink?>(null) }
    // Hosted by the screen, not ChatActionBar's FirstThatFits SubcomposeLayout: opening the PR
    // panel in the Inspector shrinks the detail pane and can switch bar stages mid-presentation.
    var actionBarPullRequest by remember(id) { mutableStateOf<ActionBarPullRequest?>(null) }
    var writing by remember(scope, id) { mutableStateOf<SessionInfoBar.Action?>(null) }
    val prefs = remember { appContext.getSharedPreferences("lody.chat", android.content.Context.MODE_PRIVATE) }
    val writeTexts = WriteTexts(
        stringResource(R.string.bar_merge_pending), stringResource(R.string.bar_merge_done), stringResource(R.string.bar_merge_error),
        stringResource(R.string.bar_ready_error),
        WriteErrors.associateWith { code -> stringResource(writeErrorText(code)) },
    )
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val writePullRequest: (CatalogPullRequest, String?) -> Unit = write@{ pr, method ->
        if (writing != null) return@write
        prUpdates.begin(pr, merged = method != null)
        writing = if (method != null) SessionInfoBar.Action.Merge else SessionInfoBar.Action.ReadyForReview
        if (method != null) coroutines.launch {
            snackbar.showSnackbar(writeTexts.mergePending)
        }
        coroutines.launch {
            val message = try {
                if (method != null) repository.mergePullRequest(scope, pr.repository, pr.number, method)
                else repository.markReady(scope, pr.repository, pr.number)
                prUpdates.finish(success = true)
                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.Confirm)
                // Merge appears once GitHub computes the merge state, not when the computer's
                // PR poller next refreshes the catalog. Cancelled with the screen.
                if (method == null) coroutines.launch {
                    PullRequestMergeSettle.run(
                        read = { repository.mergeState(scope, pr.repository, pr.number) },
                        sleep = { kotlinx.coroutines.delay(PullRequestMergeSettle.INTERVAL_MS) },
                    )?.let { merge ->
                        prUpdates.observeMerge(pr, merge)
                        mergeObserved++
                    }
                }
                if (method != null) writeTexts.mergeDone else null
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.Reject)
                (error as? GitHubWriteFailure)?.code?.let { writeTexts.errors[it] }
                    ?: if (method != null) writeTexts.mergeError else writeTexts.readyError
            } finally {
                prUpdates.finish(success = false)
                writing = null
            }
            if (message != null) {
                snackbar.currentSnackbarData?.dismiss()
                snackbar.showSnackbar(message)
            }
        }
    }
    mergeTarget?.let { target ->
        MergeSheet(
            "${target.repository} #${target.number}",
            preferred = prefs.getString("prMergeMethod", "merge") ?: "merge",
            onDismiss = { mergeTarget = null },
            onMerge = { method ->
                mergeTarget = null
                // Re-check at the confirmation: the PR may have entered the merge queue or closed
                // while the sheet was open. The latest synced catalog decides; no extra request.
                val synced = prUpdates.apply(session ?: return@MergeSheet).let { it.pullRequests + it.projectRun?.pullRequests.orEmpty() }
                val latest = PullRequestQueue.mergeTarget(target, synced) ?: return@MergeSheet
                prefs.edit().putString("prMergeMethod", method).apply()
                writePullRequest(latest, method)
            },
        )
    }
    val deleteTexts = listOf(
        stringResource(R.string.pr_delete_branch_done), stringResource(R.string.pr_delete_branch_error),
        stringResource(R.string.pr_error_delete_unknown), stringResource(R.string.pr_error_branch_protected),
    )
    // The PR panel (web's PR tab on mobile): Merge while open and not already in GitHub's merge
    // queue, Delete branch once merged.
    val panelFor: (CatalogPullRequest) -> PullRequestPanel = { pr ->
        PullRequestPanel(
            canMerge = pr.displayStatus == "open" && writing == null,
            merging = writing == SessionInfoBar.Action.Merge,
            onMerge = { if (writing == null) mergeTarget = pr },
            branchExists = { repository.headBranchExists(scope, pr.repository, pr.number) },
            deleteBranch = { done ->
                // Outlives the sheet; one request, never retried.
                coroutines.launch {
                    val (deleted, message) = try {
                        repository.deleteBranch(scope, pr.repository, pr.number)
                        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.Confirm)
                        true to deleteTexts[0]
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (error: Exception) {
                        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.Reject)
                        val code = (error as? GitHubWriteFailure)?.code
                        false to when (code) {
                            "delete_unknown" -> deleteTexts[2]
                            "branch_protected", "branch_not_deletable" -> deleteTexts[3]
                            else -> code?.let { writeTexts.errors[it] } ?: deleteTexts[1]
                        }
                    }
                    done(deleted)
                    snackbar.currentSnackbarData?.dismiss()
                    snackbar.showSnackbar(message)
                }
            },
        )
    }
    val unlinkFailed = stringResource(R.string.bar_pr_links_unlink_failed)
    // Transcript links to a file on the session's computer open in ProjectFilesSheet (preview or
    // native open/save/share, iOS `openMessageLink`); any valid GitHub PR link opens the PR panel;
    // other links go to the browser. iOS `openPullRequestLink`.
    val browser = androidx.compose.ui.platform.LocalUriHandler.current
    val repositories = context.repositories
    var previewFile by remember(id) { mutableStateOf<String?>(null) }
    var inlineImagePreview by remember(id) { mutableStateOf<Triple<String, ByteArray, String>?>(null) }
    val transcriptLinks = remember(browser, repositories, onOpenSessionLink) {
        object : androidx.compose.ui.platform.UriHandler {
            override fun openUri(uri: String) {
                val file = ChatFileLink.parse(uri)
                val sessionLink = if (file == null) app.lody.android.home.SessionAppLinks.parse(uri) else null
                val link = if (file == null && sessionLink == null) PullRequestLink.resolve(uri, repositories) else null
                when {
                    file != null -> previewFile = file.path
                    sessionLink != null && onOpenSessionLink != null -> onOpenSessionLink(sessionLink)
                    link != null -> linkedPullRequest = link
                    else -> runCatching { browser.openUri(uri) }
                }
            }
        }
    }
    var browsingFiles by remember(id) { mutableStateOf(false) }
    // Scopes project-file image previews to this account/workspace/session; cleared with the shared
    // image caches on logout, account switch or workspace degradation.
    val projectImageCachePrefix = remember(scope, id) {
        app.lody.android.images.ProjectImageCache.keyPrefix(scope.accountId, scope.workspaceId, id)
    }
    val transcriptMediaHost = remember(repository, scope, id, projectImageCachePrefix) {
        TranscriptMediaHost(
            readFile = { path -> repository.readFileContent(scope, id, path) },
            imageCachePrefix = projectImageCachePrefix,
            onOpenFile = { path -> previewFile = path },
            onOpenImage = { path, bytes, key -> inlineImagePreview = Triple(SessionFiles.safeName(path), bytes, key) },
        )
    }
    val sessionPagingKey = "${scope.accountId}:${scope.workspaceId}:$id"
    if (browsingFiles) ProjectFilesSheet(
        listDir = { path, cursor, limit -> repository.listDir(scope, id, path, cursor, limit) },
        readFile = { path -> repository.readFile(scope, id, path) },
        readFileChunk = { file, offset, revision -> repository.readFileChunk(scope, id, file, offset, revision) },
        imageCachePrefix = projectImageCachePrefix,
        openExternal = { uri -> runCatching { browser.openUri(uri) } },
        onDismiss = { browsingFiles = false },
        sessionKey = sessionPagingKey,
    )
    // Hosted by the screen, not the action bar: a catalog refresh can change which bar layout
    // fits (a running turn empties its actions), and must not unmount an open sheet.
    var workspaceChangesScope by remember(id) { mutableStateOf<DiffScope?>(null) }
    // The menu's uncommitted read seeds the sheet, so the same list is not fetched twice.
    var uncommittedChanges by remember(id) { mutableStateOf<WorkspaceChanges.Ready?>(null) }
    var uncommittedLoadedAt by remember(id) { mutableStateOf(0L) }
    workspaceChangesScope?.let { diffScope ->
        WorkspaceChangesSheet(
            loadChanges = { cursor, limit -> repository.workspaceChanges(scope, id, diffScope, cursor, limit) },
            loadDiff = { path, cursor -> repository.fileDiff(scope, id, path, diffScope, cursor) },
            initial = uncommittedChanges.takeIf {
                diffScope == DiffScope.Uncommitted &&
                    System.currentTimeMillis() - uncommittedLoadedAt <= UncommittedCacheTtlMs
            },
            uncommitted = diffScope == DiffScope.Uncommitted,
            onDismiss = { workspaceChangesScope = null },
            sessionKey = sessionPagingKey,
        )
    }
    previewFile?.let { path ->
        ProjectFilesSheet(
            listDir = { relative, cursor, limit -> repository.listDir(scope, id, relative, cursor, limit) },
            readFile = { file -> repository.readFile(scope, id, file) },
            readFileChunk = { file, offset, revision -> repository.readFileChunk(scope, id, file, offset, revision) },
            imageCachePrefix = projectImageCachePrefix,
            openExternal = { uri -> runCatching { browser.openUri(uri) } },
            onDismiss = { previewFile = null },
            startFile = path,
            sessionKey = sessionPagingKey,
        )
    }
    inlineImagePreview?.let { (fileName, bytes, cacheKey) ->
        BytesImageViewer(
            bytes = bytes,
            fileName = fileName,
            cacheKey = cacheKey,
            onDismiss = { inlineImagePreview = null },
        )
    }
    val link = linkedPullRequest
    val prTarget = actionBarPullRequest
    val primary = bar?.pullRequest
    val catalogView = when {
        link != null -> primary?.takeIf { it.number == link.number && it.repository.equals(link.repository, ignoreCase = true) }
            ?.let { PullRequestView.of(bar, it) }
        prTarget == ActionBarPullRequest.Primary && primary != null -> PullRequestView.of(bar, primary)
        prTarget is ActionBarPullRequest.GroupMember -> {
            val member = bar?.group?.members?.firstOrNull { it.id == prTarget.memberId }
            member?.pullRequest?.let { pr ->
                PullRequestView(
                    pr, member.branch.orEmpty(), member.diffAdded ?: 0, member.diffRemoved ?: 0,
                    pr.url ?: PullRequestLink(pr.repository, pr.number).url,
                )
            }
        }
        else -> null
    }
    val reference = catalogView?.pr ?: link?.reference(context.session?.pullRequests.orEmpty())
    if (reference != null) {
        if (reference.isGitLab) {
            LaunchedEffect(reference.resolvedUrl) {
                val target = app.lody.android.prs.PullRequestsOverviewModel.safeHttpUrl(reference.resolvedUrl)
                if (target != null) runCatching { browser.openUri(target) }
                linkedPullRequest = null
                actionBarPullRequest = null
            }
        } else {
            key(scope, reference.repository, reference.number) {
                PullRequestSheet(
                    reference, catalogView, repository, scope, panelFor,
                    onCopied = { coroutines.launch { snackbar.showSnackbar(it) } },
                    onDismiss = { linkedPullRequest = null; actionBarPullRequest = null },
                )
            }
        }
    }
    // Remote previews. Device sessions and managed browser WebViews live in `application.previewCache`
    // so switching conversations keeps them alive until explicit Stop, eviction, or logout.
    val iosEntry = remember(scope, id) {
        application.previewCache.device(scope, id, DevicePlatform.IOS) { repository.deviceControl(scope, DevicePlatform.IOS, id, it) }
    }
    val androidEntry = remember(scope, id) {
        application.previewCache.device(scope, id, DevicePlatform.ANDROID) { repository.deviceControl(scope, DevicePlatform.ANDROID, id, it) }
    }
    val iosPreview = iosEntry.session
    val androidPreview = androidEntry.session
    var devicePage by remember(scope, id) { mutableStateOf<DevicePlatform?>(null) }
    var simulatorUpgrade by remember(scope, id) { mutableStateOf(false) }
    var emulatorUpgrade by remember(scope, id) { mutableStateOf(false) }
    var browserEmptyDialog by remember(scope, id) { mutableStateOf(false) }
    val browserPanel = remember(scope, id) { BrowserPreviewPanel(coroutines, application.previewCache, scope, id) }
    var browserBusy by remember(scope, id) { mutableStateOf(false) }
    var browserCheckJob by remember(scope, id) { mutableStateOf<Job?>(null) }
    DisposableEffect(scope, id) { onDispose { browserCheckJob?.cancel(); browserPanel.dispose() } }
    val openDevice: (DevicePlatform) -> Unit = { platform ->
        if (platform == DevicePlatform.IOS && context.machineSimulator == "upgrade-required") { simulatorUpgrade = true }
        else {
            cloudRepo?.ensureAwakeForExplicitAction(scope, session?.machineId)
            devicePage = platform
        }
    }
    val previewTexts = PreviewTexts(
        stringResource(R.string.preview_unsupported), stringResource(R.string.preview_unauthorized), stringResource(R.string.preview_generic),
        stringResource(R.string.preview_stopped), stringResource(R.string.preview_stopped_with_process), stringResource(R.string.preview_stop_failed), stringResource(R.string.preview_failed),
    )
    val previewIosRequiresMacOs = stringResource(R.string.preview_ios_requires_macos)
    val previewOwnerOnly = stringResource(R.string.preview_owner_only)
    val previewMachineOffline = stringResource(R.string.preview_machine_offline)
    val previewBrowserPrompt = stringResource(R.string.preview_browser_prompt)
    val supportsPreviewStopProcess = (context.machineCapabilities["previewStopProcess"] ?: 0) >= 1
    val supportsIosShutdown = (context.machineCapabilities["iosSimulatorShutdown"] ?: 0) >= 1
    val supportsAndroidShutdown = (context.machineCapabilities["androidEmulatorShutdown"] ?: 0) >= 1
    val previewClipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val previewCopiedText = stringResource(R.string.preview_link_copied)
    val verifyCachedBrowser: (PreviewCache.BrowserEntry) -> Unit = verify@{ entry ->
        browserCheckJob?.cancel()
        if (!entry.isValid()) {
            entry.linkStatus = BrowserLinkStatus.NEEDS_REGENERATE
            return@verify
        }
        entry.linkStatus = BrowserLinkStatus.CHECKING
        browserCheckJob = coroutines.launch {
            try {
                val reply = repository.browserPreview(scope, id, BrowserPreviewAction.STATUS)
                when {
                    reply.active == true -> {
                        val nextExpiresAt = PreviewCache.resolveExpiresAt(reply.expiresAt)
                        val remoteUrl = reply.url
                        val remoteOrigin = PreviewUrls.origin(remoteUrl)
                        if (remoteUrl != null && remoteOrigin != null && remoteOrigin != PreviewUrls.origin(entry.url)) {
                            entry.updateLink(PreviewCache.mergeRegeneratedUrl(remoteUrl, entry.currentUrl), nextExpiresAt)
                        } else {
                            entry.expiresAtMs = nextExpiresAt
                        }
                        entry.linkStatus = BrowserLinkStatus.IDLE
                    }
                    reply.active == false -> entry.linkStatus = BrowserLinkStatus.NEEDS_REGENERATE
                    else -> entry.linkStatus = BrowserLinkStatus.UNCONFIRMED
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { entry.linkStatus = BrowserLinkStatus.UNCONFIRMED }
        }
    }
    val openBrowserPreview: () -> Unit = {
        if (!browserBusy) {
            browserPanel.open(browserCandidate?.label.orEmpty(), verifyCachedBrowser) {
                cloudRepo?.ensureAwakeForExplicitAction(scope, session?.machineId)
                repository.browserPreview(scope, id, BrowserPreviewAction.CREATE)
            }
        }
    }
    val copyBrowserLink: () -> Unit = copy@{
        val cached = application.previewCache.browser(scope, id)
        if (cached != null && cached.isValid() && PreviewUrls.origin(cached.url) != null) {
            previewClipboard.setText(androidx.compose.ui.text.AnnotatedString(cached.url))
            android.widget.Toast.makeText(appContext, previewCopiedText, android.widget.Toast.LENGTH_SHORT).show()
            return@copy
        }
        if (browserBusy || browserPanel.connecting) return@copy
        cloudRepo?.ensureAwakeForExplicitAction(scope, session?.machineId)
        browserBusy = true
        coroutines.launch {
            val message = try {
                val reply = repository.browserPreview(scope, id, BrowserPreviewAction.CREATE)
                when {
                    reply.error != null -> previewTexts.error(reply.error, reply.message)
                    PreviewUrls.origin(reply.url) == null -> previewTexts.generic
                    else -> {
                        val entry = application.previewCache.storeBrowser(
                            scope, id, reply.url!!,
                            PreviewCache.resolveExpiresAt(reply.expiresAt),
                            browserCandidate?.label.orEmpty(),
                        )
                        previewClipboard.setText(androidx.compose.ui.text.AnnotatedString(entry.url))
                        android.widget.Toast.makeText(appContext, previewCopiedText, android.widget.Toast.LENGTH_SHORT).show()
                        null
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { previewTexts.failed }
            finally { browserBusy = false }
            if (message != null) snackbar.showSnackbar(message)
        }
    }
    val regenerateBrowserPreview: () -> Unit = regen@{
        val entry = browserPanel.entry ?: application.previewCache.browser(scope, id) ?: return@regen
        if (browserBusy || entry.linkStatus == BrowserLinkStatus.REGENERATING) return@regen
        cloudRepo?.ensureAwakeForExplicitAction(scope, session?.machineId)
        browserCheckJob?.cancel()
        browserBusy = true
        entry.linkStatus = BrowserLinkStatus.REGENERATING
        val previousPage = entry.currentUrl
        coroutines.launch {
            val message = try {
                val reply = repository.browserPreview(scope, id, BrowserPreviewAction.CREATE, restart = true)
                when {
                    reply.error != null -> {
                        entry.linkStatus = BrowserLinkStatus.NEEDS_REGENERATE
                        previewTexts.error(reply.error, reply.message)
                    }
                    PreviewUrls.origin(reply.url) == null -> {
                        entry.linkStatus = BrowserLinkStatus.NEEDS_REGENERATE
                        previewTexts.generic
                    }
                    else -> {
                        val merged = PreviewCache.mergeRegeneratedUrl(reply.url!!, previousPage)
                        entry.updateLink(merged, PreviewCache.resolveExpiresAt(reply.expiresAt))
                        entry.linkStatus = BrowserLinkStatus.IDLE
                        null
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                entry.linkStatus = BrowserLinkStatus.NEEDS_REGENERATE
                previewTexts.failed
            }
            finally { browserBusy = false }
            if (message != null) snackbar.showSnackbar(message)
        }
    }
    val stopBrowserPreview: (Boolean) -> Unit = stop@{ stopProcess ->
        if (browserBusy || browserPanel.connecting) return@stop
        browserCheckJob?.cancel()
        browserBusy = true
        coroutines.launch {
            val message = try {
                val reply = repository.browserPreview(scope, id, BrowserPreviewAction.REVOKE, stopProcess = stopProcess)
                when {
                    reply.error != null -> previewTexts.error(reply.error, reply.message)
                    else -> {
                        application.previewCache.removeBrowser(scope, id)
                        browserPanel.dispose()
                        if (stopProcess) previewTexts.stoppedWithProcess else previewTexts.stopped
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { previewTexts.stopFailed }
            finally { browserBusy = false }
            if (message != null) snackbar.showSnackbar(message)
        }
    }
    val handleRemotePreview: (RemotePreviewTarget) -> Unit = { target ->
        val cachedBrowser = application.previewCache.browser(scope, id) != null
        val decision = RemotePreviewPolicy.evaluate(
            target = target,
            sessionUserId = session?.userId,
            currentUserId = scope.accountId,
            machineSimulator = context.machineSimulator,
            machineEmulator = context.machineEmulator,
            machineCapabilities = context.machineCapabilities,
            machineOnline = machineOnline,
            hasBrowserCandidate = browserCandidate != null || cachedBrowser,
            hasCachedBrowser = cachedBrowser,
            iosRunning = iosPreview.running,
            androidRunning = androidPreview.running,
        )
        when (decision) {
            RemotePreviewDecision.OpenBrowser -> openBrowserPreview()
            RemotePreviewDecision.BrowserEmpty -> browserEmptyDialog = true
            is RemotePreviewDecision.OpenDevice -> openDevice(decision.platform)
            RemotePreviewDecision.RequiresMacOS -> coroutines.launch { snackbar.showSnackbar(previewIosRequiresMacOs) }
            RemotePreviewDecision.OwnerOnly -> coroutines.launch { snackbar.showSnackbar(previewOwnerOnly) }
            RemotePreviewDecision.MachineOffline -> coroutines.launch { snackbar.showSnackbar(previewMachineOffline) }
            is RemotePreviewDecision.UpgradeRequired -> when (decision.target) {
                RemotePreviewTarget.BROWSER -> coroutines.launch { snackbar.showSnackbar(previewTexts.unsupported) }
                RemotePreviewTarget.IOS_SIMULATOR -> simulatorUpgrade = true
                RemotePreviewTarget.ANDROID_EMULATOR -> emulatorUpgrade = true
            }
        }
    }
    val previewMenu = PreviewMenu(
        browserLabel = browserCandidate?.label,
        browserBusy = browserBusy,
        iosDimmed = RemotePreviewPolicy.isIosSimulatorDimmed(context.machineSimulator),
        onBrowser = { handleRemotePreview(RemotePreviewTarget.BROWSER) },
        onIosSimulator = { handleRemotePreview(RemotePreviewTarget.IOS_SIMULATOR) },
        onAndroidEmulator = { handleRemotePreview(RemotePreviewTarget.ANDROID_EMULATOR) },
    )
    // Device capsules in the action bar: shown once the agent started a preview (catalog request id)
    // or one is running. The CLI records an agent start on the conversation that owns the device,
    // so a Tab reads its main conversation's request id.
    val previewOwner = session?.let { current -> current.parentSessionId?.let { parent -> context.relatedSessions.firstOrNull { it.id == parent } } ?: current }
    val devicePlatforms = buildList {
        if (context.machineSimulator == "available" && (previewOwner?.iosSimulatorPreviewRequestId != null || iosPreview.running)) add(DevicePlatform.IOS)
        if (context.machineEmulator && (previewOwner?.androidEmulatorPreviewRequestId != null || androidPreview.running)) add(DevicePlatform.ANDROID)
    }
    if (simulatorUpgrade) AlertDialog(
        onDismissRequest = { simulatorUpgrade = false },
        text = { Text(stringResource(R.string.preview_ios_upgrade, context.machineName)) },
        confirmButton = { TextButton(onClick = { simulatorUpgrade = false }) { Text(stringResource(R.string.preview_ok)) } },
    )
    if (emulatorUpgrade) AlertDialog(
        onDismissRequest = { emulatorUpgrade = false },
        text = { Text(stringResource(R.string.preview_android_upgrade, context.machineName)) },
        confirmButton = { TextButton(onClick = { emulatorUpgrade = false }) { Text(stringResource(R.string.preview_ok)) } },
    )
    if (browserEmptyDialog) {
        AlertDialog(
            onDismissRequest = { browserEmptyDialog = false },
            title = { Text(stringResource(R.string.preview_browser_empty_title)) },
            text = { Text(stringResource(R.string.preview_browser_empty_message)) },
            confirmButton = {
                TextButton(
                    enabled = canEdit,
                    onClick = {
                        browserEmptyDialog = false
                        prompt = RemotePreviewPolicy.appendDraftPrompt(prompt, previewBrowserPrompt)
                        runCatching { composerFocusRequester.requestFocus() }
                    },
                ) { Text(stringResource(R.string.preview_browser_empty_insert)) }
            },
            dismissButton = {
                TextButton(onClick = { browserEmptyDialog = false }) { Text(stringResource(R.string.preview_cancel)) }
            },
        )
    }
    devicePage?.let { platform ->
        val entry = if (platform == DevicePlatform.IOS) iosEntry else androidEntry
        val canShutdown = if (platform == DevicePlatform.ANDROID) supportsAndroidShutdown else supportsIosShutdown
        DevicePreviewPage(entry.session, cached = entry, canShutdownDevice = canShutdown) { devicePage = null }
    }
    if (browserPanel.visible) {
        BrowserPreviewPage(
            label = browserCandidate?.label.orEmpty(),
            entry = browserPanel.entry,
            failure = browserPanel.failure,
            onRetry = openBrowserPreview,
            onInsert = if (!canEdit) null else ({
                browserPanel.close()
                prompt = RemotePreviewPolicy.appendDraftPrompt(prompt, previewBrowserPrompt)
                runCatching { composerFocusRequester.requestFocus() }
                Unit
            }),
            stopping = browserBusy,
            canStopProcess = supportsPreviewStopProcess,
            onRegenerate = regenerateBrowserPreview,
            onStop = stopBrowserPreview,
            onCopy = copyBrowserLink,
            onClose = browserPanel::close,
        )
    }
    val prompts = SessionInfoBar.Prompts(
        stringResource(R.string.bar_prompt_createPrOrigin), stringResource(R.string.bar_prompt_createDraftPrOrigin),
        stringResource(R.string.bar_prompt_createPr), stringResource(R.string.bar_prompt_createDraftPr),
        stringResource(R.string.bar_prompt_prBranchUpkeep), stringResource(R.string.bar_prompt_commitAndPush),
        stringResource(R.string.bar_prompt_resolveConflicts), stringResource(R.string.bar_prompt_fixCi),
    )

    val colors = LodyTheme.colors
    var activeShareScope by remember { mutableStateOf<Pair<RuntimeScope, String>?>(scope to id) }
    DisposableEffect(scope, id) {
        activeShareScope = scope to id
        onDispose { if (activeShareScope == (scope to id)) activeShareScope = null }
    }
    var shareSelectionData by remember(scope, id) { mutableStateOf<ConversationShareData?>(null) }
    var shareSelectedIds by remember(scope, id) { mutableStateOf(emptySet<String>()) }
    var sharePreviewOpen by remember(scope, id) { mutableStateOf(false) }
    var shareLoading by remember(scope, id) { mutableStateOf(false) }
    val selectingForShare = shareSelectionData != null
    PermissionSheetHost(
        scope = scope,
        sessionId = id,
        tabClosed = context.session?.isTabClosed == true,
        selectingForShare = selectingForShare,
        controlReady = controlReady,
        holders = decisionHolders,
        confirmed = confirmed,
        awaitingUserSince = session?.awaitingUserSince,
        loadDetail = { entryId, itemId -> repository.detail(scope, id, entryId, itemId) },
        respond = { entryId, itemId, requestId, optionId, answers ->
            cloudRepo?.ensureAwakeForExplicitAction(scope, session?.machineId)
            repository.respondPermission(scope, id, entryId, itemId, requestId, optionId, answers)
        },
    )
    val findController = remember(scope, id, initialFindQuery) { ChatFindController(initialFindQuery) }
    var findBarHeightPx by remember(scope, id) { mutableIntStateOf(0) }
    LaunchedEffect(findController.open) { if (!findController.open) findBarHeightPx = 0 }
    LaunchedEffect(isDraftTab, context.session?.isTabClosed) {
        if (isDraftTab || context.session?.isTabClosed == true) findController.close()
    }
    val openFind: () -> Unit = {
        if (selectingForShare) {
            sharePreviewOpen = false
            shareSelectionData = null
            shareSelectedIds = emptySet()
        }
        focusManager.clearFocus()
        findController.openFind(initialQuery = "", keyboard = true)
    }
    val closeFind: () -> Unit = {
        findController.close()
        dismissKeyboard()
    }
    val latestComposerFocused by rememberUpdatedState(composerFocused)
    val latestSelectingForShare by rememberUpdatedState(selectingForShare)
    val dismissKeyboardOnTap: () -> Unit = remember(dismissKeyboard, findController) {
        {
            if ((latestComposerFocused || findController.open) && !latestSelectingForShare) {
                dismissKeyboard()
            }
        }
    }
    LaunchedEffect(isPlaintextWorkspace, context.session?.isTabClosed) {
        if (!isPlaintextWorkspace || context.session?.isTabClosed == true) {
            sharePreviewOpen = false
            shareSelectionData = null
            shareSelectedIds = emptySet()
        }
    }
    val uiContext = LocalContext.current
    var selectedAutomationNoteId by remember(scope, id) { mutableStateOf<String?>(null) }
    var automationSettingsOpen by remember(scope, id) { mutableStateOf(false) }
    var autoDeliveryStartOpen by remember(scope, id) { mutableStateOf(false) }
    val automationNotes = remember(uiContext, autoDeliveryStatus, automationState.waits, automationState.listError, selectingForShare) {
        if (selectingForShare) emptyList()
        else AutomationPresentation.buildNotes(
            context = uiContext,
            autoDelivery = autoDeliveryStatus,
            waits = automationState.waits,
            statusUnavailable = automationState.listError,
        )
    }
    BackHandler(enabled = findController.open) { closeFind() }
    BackHandler(enabled = selectingForShare && !sharePreviewOpen) {
        shareSelectionData = null
        shareSelectedIds = emptySet()
    }
    val selectableShareIds = remember(shareSelectionData, loadedShareEntryIds) {
        shareSelectionData?.let { ChatMessageSelection.selectableIds(it, loadedShareEntryIds) }.orEmpty()
    }
    val selectedShareMessages = remember(shareSelectionData, shareSelectedIds, loadedShareEntryIds) {
        shareSelectionData?.let { ChatMessageSelection.selectedMessages(it, shareSelectedIds, loadedShareEntryIds) }.orEmpty()
    }
    val shareEmptyText = stringResource(R.string.share_image_empty)
    val shareLoadFailedText = stringResource(R.string.share_image_load_failed)
    val currentLoadedEntryIds by rememberUpdatedState(loadedShareEntryIds)
    val startShareImage: () -> Unit = startShare@{
        if (shareLoading || isDraftTab || context.session?.isTabClosed == true) return@startShare
        if (runCatching { application.account.requirePlaintext(scope) }.isFailure) return@startShare
        shareLoading = true
        coroutines.launch {
            try {
                val loaded = repository.shareMessages(scope, id)
                if (activeShareScope != (scope to id) || runCatching { application.account.requirePlaintext(scope) }.isFailure) {
                    return@launch
                }
                val candidates = ChatMessageSelection.selectableIds(loaded, currentLoadedEntryIds)
                if (candidates.isEmpty()) {
                    snackbar.showSnackbar(shareEmptyText)
                } else {
                    findController.close()
                    focusManager.clearFocus()
                    shareSelectionData = loaded
                    shareSelectedIds = emptySet()
                    sharePreviewOpen = false
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                snackbar.showSnackbar(shareLoadFailedText)
            } finally {
                shareLoading = false
            }
        }
    }
    val listState = rememberTranscriptListState()
    val awayFromLatestState = remember(listState) { mutableStateOf(false) }
    val onAwayFromLatest = remember(awayFromLatestState) { { away: Boolean -> awayFromLatestState.value = away } }
    val headerHeight = LodySize.controlLg + LodySpacing.md
    var containerHeightPx by remember { mutableIntStateOf(0) }
    var columnHeightPx by remember { mutableIntStateOf(0) }
    var chromeHeightPx by remember { mutableIntStateOf(0) }
    var bottomDockHeightPx by remember { mutableIntStateOf(0) }
    val backdrop = rememberLodyBackdrop(colors.bgBase)
    CompositionLocalProvider(LocalLodyBackdrop provides backdrop) {
    Scaffold(
        containerColor = colors.bgBase,
        snackbarHost = { SnackbarHost(snackbar) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { padding ->
        val headerRoom = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding() + headerHeight
        val density = LocalDensity.current
        // The composer never rises under the floating header: when the room above the composer and
        // keyboard is smaller than the header, the @ panel gives up rows first, down to its
        // minimum, since its lists scroll (iOS `ChatComposerView.fitPageRoom`). Computing this
        // from the column and bottom chrome avoids feeding `MentionDock`'s own expand animation
        // back through the transcript box's `onSizeChanged`.
        val mentionDockHeight = remember(headerRoom, density) {
            derivedStateOf {
                with(density) {
                    fitMentionDockHeight(columnHeightPx.toDp(), headerRoom, chromeHeightPx.toDp())
                }
            }
        }
        val overlayCrowded = remember(headerRoom, density) {
            derivedStateOf {
                containerHeightPx > 0 &&
                    with(density) { (containerHeightPx - bottomDockHeightPx).toDp() } <
                    headerRoom + LodySize.controlLg + LodySpacing.sm
            }
        }
        Box(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(horizontalInsetsSides))
                .imePadding()
                .onSizeChanged { containerHeightPx = it.height },
        ) {
            // Tracks the available height clear of the bottom navigation bar / cutout after IME
            // consumption so `fitMentionDockHeight` sees the same space as before.
            Spacer(
                Modifier
                    .fillMaxHeight()
                    .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Bottom))
                    .onSizeChanged { columnHeightPx = it.height },
            )
            val closedOrDraft = context.session?.isTabClosed == true || creationUnconfirmed || isDraftTab
            val liveStatusLabel = if (closedOrDraft) null else rememberLiveStatusLabel(liveStatus)
            val botWorkingFallback = stringResource(R.string.bot_status_working)
            val effectiveLiveStatusLabel = when {
                closedOrDraft -> null
                isBotConversation -> botLiveStatus ?: liveStatusLabel ?: botWorkingFallback.takeIf { hasStreamingAssistant && liveStatus != null }
                else -> liveStatusLabel
            }
            val botDesktopOnlyText = stringResource(R.string.bot_card_action_desktop_only)
            val findBarRoom = if (findController.open) with(density) { findBarHeightPx.toDp() } else LodySpacing.none
            val top = headerRoom + findBarRoom
            val tabletop = app.lody.android.home.LocalLodyWindowMetrics.current.tabletop
            ScopedTabletopTranscriptBox(
                tabletop = tabletop,
                enabled = !selectingForShare && context.session?.isTabClosed != true,
                bottomDockHeightPx = { bottomDockHeightPx },
                backdrop = backdrop,
            ) { bottomInset ->
                ScopedTranscriptSlot(
                    entriesProvider = { entriesState.value },
                    currentSessionId = id,
                    relatedSessions = context.relatedSessions,
                    roles = roles,
                    authorsByMessage = authorsByMessage,
                    members = members,
                    me = context.me,
                    memberLabel = memberLabel,
                    pendingEntries = pendingEntries,
                    forgotten = forgotten,
                    unconfirmedTurnIds = unconfirmedTurnIds,
                    optimisticLiveTurnId = optimisticLiveTurnId,
                ) { all ->
                    if (context.session?.isTabClosed == true || all.isEmpty()) {
                        Box(Modifier.fillMaxSize().dismissesKeyboardOnTap(dismissKeyboardOnTap).padding(top = top, bottom = bottomInset), contentAlignment = Alignment.Center) {
                            if (context.session?.isTabClosed != true && (isDraftTab || status == "live") && isBotConversation && context.bot != null) {
                                BotEmptyConversationState(bot = context.bot)
                            } else {
                                val emptyText = when {
                                    context.session?.isTabClosed == true -> stringResource(R.string.chat_tabs_all_closed)
                                    isDraftTab || status == "live" -> stringResource(R.string.chat_empty)
                                    status == "offline" -> stringResource(R.string.chat_offline)
                                    else -> stringResource(R.string.chat_loading)
                                }
                                Text(emptyText, style = LodyTheme.typography.body, color = colors.textSecondary)
                            }
                        }
                    } else {
                        // The transcript scrolls under the floating header and behind the translucent bottom chrome.
                        val transcriptSelection = remember { TranscriptSelection() }
                        LaunchedEffect(selectingForShare) { if (selectingForShare) transcriptSelection.clear() }
                        val transcriptShareSelection = remember(selectingForShare, selectableShareIds, shareSelectedIds) {
                            if (!selectingForShare) null
                            else TranscriptShareSelection(
                                selectableIds = selectableShareIds.toSet(),
                                selectedIds = shareSelectedIds,
                                onToggle = { entryId -> shareSelectedIds = ChatMessageSelection.toggle(shareSelectedIds, entryId) },
                            )
                        }
                        var pendingGenuiDownload by remember(id) { mutableStateOf<Pair<String, String>?>(null) }
                        val genuiSavedText = stringResource(R.string.chat_file_saved)
                        val genuiSaveFailedText = stringResource(R.string.chat_file_save_failed)
                        val genuiCopiedText = stringResource(R.string.message_copied)
                        val genuiCopyFailedText = stringResource(R.string.genui_copy_failed)
                        val genuiDownloadTooLargeText = stringResource(R.string.genui_download_too_large)
                        val genuiSessionUnavailableText = stringResource(R.string.session_link_unavailable)
                        val genuiSaveLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                            androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/plain"),
                        ) { uri ->
                            val payload = pendingGenuiDownload ?: return@rememberLauncherForActivityResult
                            pendingGenuiDownload = null
                            if (uri == null) return@rememberLauncherForActivityResult
                            coroutines.launch {
                                val saved = withContext(Dispatchers.IO) {
                                    runCatching {
                                        appContext.contentResolver.openOutputStream(uri)?.use { out ->
                                            out.write(payload.second.toByteArray(Charsets.UTF_8))
                                        } != null
                                    }.getOrDefault(false)
                                }
                                snackbar.showSnackbar(if (saved) genuiSavedText else genuiSaveFailedText)
                            }
                        }
                        val genuiSendPromptAction: ((String) -> Unit)? =
                            if (canSend && !context.readOnly && context.session?.isTabClosed != true && !selectingForShare) {
                                { promptText: String ->
                                    val trimmed = promptText.trim()
                                    if (trimmed.isNotEmpty()) sendText(trimmed, emptyList(), emptyList())
                                }
                            } else {
                                null
                            }
                        val genuiHostActions = GenuiHostActions(
                            workspaceId = scope.workspaceId,
                            currentUserId = context.me?.id ?: scope.accountId,
                            sendPrompt = genuiSendPromptAction,
                            fillPrompt = if (canEdit && !context.readOnly && !selectingForShare) {
                                { text: String -> prompt = text }
                            } else {
                                null
                            },
                            copyText = { text -> copyTextToClipboard(appContext, text) },
                            openFile = { target ->
                                previewFile = resolveGenuiPreviewFilePath(target)
                            },
                            openSession = onOpenSessionLink,
                            openToday = { target ->
                                when {
                                    onOpenTodayTarget != null -> onOpenTodayTarget(target)
                                    onOpenToday != null -> onOpenToday()
                                }
                            },
                            downloadText = { filename, content, _ ->
                                pendingGenuiDownload = filename to content
                                runCatching { genuiSaveLauncher.launch(filename) }.onFailure {
                                    pendingGenuiDownload = null
                                    coroutines.launch { snackbar.showSnackbar(genuiSaveFailedText) }
                                }
                            },
                            showToast = { message, _ ->
                                coroutines.launch { snackbar.showSnackbar(message) }
                            },
                            copiedLabel = genuiCopiedText,
                            copyFailedLabel = genuiCopyFailedText,
                            downloadTooLargeLabel = genuiDownloadTooLargeText,
                            sessionUnavailableLabel = genuiSessionUnavailableText,
                        )
                        CompositionLocalProvider(
                            androidx.compose.ui.platform.LocalUriHandler provides transcriptLinks,
                            LocalSessionImageContext provides sessionImageContext,
                            LocalSessionFiles provides sessionFiles,
                            LocalVideoPlayer provides { localVideoPlayer = it },
                            LocalTranscriptMediaHost provides transcriptMediaHost,
                            LocalMessageQuoter provides quoter.takeIf { context.session?.isTabClosed != true && !selectingForShare },
                            LocalGenuiSendPrompt provides genuiSendPromptAction,
                            LocalGenuiHostActions provides genuiHostActions,
                            LocalTranscriptSelection provides transcriptSelection,
                            LocalAnsweredPermissionIds provides decisionHolders.permissionGate.answeredRequestIds,
                            LocalFailedPermissionAnswer provides decisionHolders.failedAnswer,
                            LocalOnPermissionAnswered provides { reqId ->
                                val gate = decisionHolders.permissionGate
                                decisionHolders.permissionGate = if (gate.open && decisionHolders.pendingPermissionTarget?.requestId == reqId) {
                                    gate.closed(answeredRequestId = reqId)
                                } else {
                                    gate.markAnswered(reqId)
                                }
                            },
                        ) { ChatTranscript(
                            all, Modifier.fillMaxSize().clearsTranscriptSelection(transcriptSelection), contentPadding = PaddingValues(top = top + if (creationNotice != null) LodySize.controlLg else LodySpacing.none, bottom = bottomInset), state = listState, scrollToLatest = scrollToLatest,
                                historyHasMore = historyHasMore, historyLoading = historyLoading,
                                loadEarlier = { repository.loadOlder(scope, id) },
                                onForgetPending = if (selectingForShare) null else ({ forgetId = it }),
                                retryablePendingIds = if (selectingForShare) emptySet() else retryablePendingIds,
                                recoveringPendingIds = if (selectingForShare) emptySet() else recoveringPendingIds,
                                onRetryPending = if (selectingForShare) null else ({ inputId ->
                                    if (inputId !in recoveringPendingIds) {
                                        cloudRepo?.ensureAwakeForExplicitAction(scope, session?.machineId)
                                        val record = outboxRecords.firstOrNull { it.turnId == inputId }
                                        if (record?.edit != null) {
                                            editRecovery = record
                                        } else if (record?.turnId == inputId && record.creation != null) {
                                            // The session write is still in doubt; retry that, not a pending input.
                                            application.sessionOutbox.retryCreation(scope, id, inputId)
                                        } else if (record?.turnId == inputId && record.phase == "failed") {
                                            application.sessionOutbox.retry(scope, id, inputId)
                                        } else {
                                            val (nextIds, started) = beginPendingRecovery(recoveringPendingIds, inputId)
                                            if (started) {
                                                recoveringPendingIds = nextIds
                                                coroutines.launch {
                                                    try {
                                                        val reply = repository.inspectInput(scope, record?.inspection()
                                                            ?: RuntimeCommand.RetryPendingInput(id, inputId))
                                                        val outcome = reply.state
                                                        val reconciled = application.sessionOutbox.reconcile(scope, id, inputId, outcome, reply.revisionId)
                                                        if (reconciled && (outcome == "not_saved" || outcome == "terminal")) {
                                                            snackbar.showSnackbar(failedText)
                                                        }
                                                    }
                                                    catch (cancelled: CancellationException) { throw cancelled }
                                                    catch (_: Exception) { snackbar.showSnackbar(recoverFailure) }
                                                    finally {
                                                        recoveringPendingIds = finishPendingRecovery(recoveringPendingIds, inputId)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }),
                                actions = if (selectingForShare) MessageActionState() else messageActions,
                                currentSessionId = id,
                                relatedSessions = context.relatedSessions,
                                navigateSession = { target -> if (!selectingForShare && SessionRelations.target(target, context.relatedSessions) != null) onSelectTab(target) },
                                loadDetail = { entryId, itemId -> repository.detail(scope, id, entryId, itemId) },
                                loadDiff = { entryId, path, cursor -> repository.turnDiff(scope, id, entryId, path, cursor) },
                                meId = context.me?.id,
                                decideProposal = if (selectingForShare) null else ({ card, accept ->
                                    if (accept) cloudRepo?.ensureAwakeForExplicitAction(scope, session?.machineId)
                                    repository.decideProposal(scope, id, card.entryId, card.itemId, accept)
                                }),
                                inspectProposal = { card -> repository.inspectProposal(scope, id, card.entryId, card.itemId) },
                                openSchedule = if (selectingForShare) null else onOpenSchedule,
                                proposalReads = proposalReads + proposalRefresh,
                                failureActions = failureActions.takeIf { context.session?.isTabClosed != true && !context.readOnly && !selectingForShare },
                                // An open conversation takes an answer once commands are ready, including during a Roost history reconnect; otherwise the approval just waits.
                                respondPermission = if (controlReady && context.session?.isTabClosed != true && !selectingForShare) ({ entryId, itemId, requestId, optionId, answers ->
                                    cloudRepo?.ensureAwakeForExplicitAction(scope, session?.machineId)
                                    repository.respondPermission(scope, id, entryId, itemId, requestId, optionId, answers)
                                }) else null,
                                codexPlanDecision = codexPlanDecisionActions,
                                shareSelection = transcriptShareSelection,
                                liveStatusLabel = effectiveLiveStatusLabel,
                                pendingReplyStartMs = pendingReplyStartMs,
                                initialUnreadAnchor = enteredUnread && initialFindQuery.isBlank(),
                                entriesSynchronized = status == "live",
                                automationNotes = automationNotes,
                                automationBusy = automationState.busy,
                                automationClockMs = automationController.clockMs,
                                onAutomationNoteClick = { note -> selectedAutomationNoteId = note.id },
                                onAutomationNoteResume = if (automationSupported && !context.readOnly) ({ _ ->
                                    automationController.resumeCollaboration()
                                }) else null,
                                onAutomationNoteSecondaryAction = if (automationSupported && !context.readOnly) ({ note ->
                                    when (val kind = note.kind) {
                                        is AutomationNoteKind.AutoDelivery -> automationController.setAutoDeliver(null)
                                        is AutomationNoteKind.Continuation -> automationController.cancelWait(kind.wait.id)
                                    }
                                }) else null,
                                onAwayFromLatest = onAwayFromLatest,
                                onPlainTap = dismissKeyboardOnTap,
                                onBlankTap = dismissKeyboardOnTap,
                                findController = findController,
                                onBotCardPrompt = if (canSend && !context.readOnly && context.session?.isTabClosed != true && !selectingForShare) {
                                    { promptText: String ->
                                        val trimmed = promptText.trim()
                                        if (trimmed.isNotEmpty()) sendText(trimmed, emptyList(), emptyList())
                                    }
                                } else null,
                                onBotCardDesktopOnly = {
                                    coroutines.launch { snackbar.showSnackbar(botDesktopOnlyText) }
                                },
                            ) }
                    }
                }
            }
            val connectionSlot = chatConnectionOverlaySlot(closedOrDraft, status, connectingShown, overflow = syncOverflow)
            val canShowScrollToLatest = context.session?.isTabClosed != true && (loadedShareEntryIds.isNotEmpty() || pendingEntries.isNotEmpty())
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                ScopedTranscriptBottomOverlay(
                    connectionSlot = connectionSlot,
                    liveStatusLabel = liveStatusLabel,
                    canShowScrollToLatest = canShowScrollToLatest,
                    awayFromLatestProvider = { awayFromLatestState.value },
                    overlayCrowdedProvider = { overlayCrowded.value },
                    onScrollToLatest = { scrollToLatest++ },
                )
                Box(Modifier.fillMaxWidth().onSizeChanged { bottomDockHeightPx = it.height }) {
                    if (selectingForShare && context.session?.isTabClosed != true) {
                        val allSelected = selectableShareIds.isNotEmpty() && selectableShareIds.all { it in shareSelectedIds }
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .background(colors.bgRaised)
                                .pointerInput(Unit) {}
                                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Bottom)),
                        ) {
                            MessageSelectionToolbar(
                                selectedCount = selectedShareMessages.size,
                                allSelected = allSelected,
                                hasSelectable = selectableShareIds.isNotEmpty(),
                                onToggleAll = {
                                    shareSelectedIds = ChatMessageSelection.toggleAll(shareSelectedIds, selectableShareIds)
                                },
                                onCancel = {
                                    sharePreviewOpen = false
                                    shareSelectionData = null
                                    shareSelectedIds = emptySet()
                                },
                                onPreview = {
                                    if (selectedShareMessages.isNotEmpty()) sharePreviewOpen = true
                                },
                            )
                        }
                    } else if (context.session?.isTabClosed != true) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .pageBottomFade()
                                .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Bottom)),
                        ) {
                            Column(Modifier.fillMaxWidth().onSizeChanged { chromeHeightPx = it.height }) {
                                if (bar != null) {
                                    ChatActionBar(
                                        bar,
                                        writing = writing,
                                        // iOS `ChatComposerView.queueGap`: 8 pt under a shown bar while
                                        // the queue is present, 0 without it.
                                        queueGap = if (queueRows.isNotEmpty()) LodySpacing.sm else 0.dp,
                                        // `writing` changes with every begin/finish, so this read recomposes with it.
                                        pullRequestBusy = writing != null && bar.pullRequest?.let(prUpdates::writes) == true,
                                        onOpenPrimaryPullRequest = { actionBarPullRequest = ActionBarPullRequest.Primary },
                                        onOpenGroupMemberPullRequest = { memberId -> actionBarPullRequest = ActionBarPullRequest.GroupMember(memberId) },
                                        onOpenWorkspaceChanges = { workspaceChangesScope = it },
                                        // The menu shows the uncommitted list's own ± instead of the branch totals.
                                        loadUncommittedTotals = {
                                            when (val changes = repository.workspaceChanges(scope, id, DiffScope.Uncommitted, limit = app.lody.android.runtime.CodeCollabPaging.DEFAULT_LIMIT)) {
                                                is WorkspaceChanges.Ready -> {
                                                    uncommittedChanges = changes
                                                    uncommittedLoadedAt = System.currentTimeMillis()
                                                    uncommittedSummary(changes)
                                                }
                                                is WorkspaceChanges.Unavailable -> null
                                            }
                                        },
                                        relations = if (hasRelations) ({ SessionRelationsChip(id, context.relatedSessions, onSelectTab) }) else null,
                                        devices = if (devicePlatforms.isNotEmpty()) ({
                                            devicePlatforms.forEach { platform ->
                                                DevicePreviewChip(platform, if (platform == DevicePlatform.IOS) iosPreview else androidPreview) { openDevice(platform) }
                                            }
                                        }) else null,
                                        onAction = { action ->
                                            // Only while still offered, so a menu left open cannot act for a state that moved on.
                                            when {
                                                writing != null || action !in bar.actions -> Unit
                                                action == SessionInfoBar.Action.Merge -> mergeTarget = bar.pullRequest
                                                action == SessionInfoBar.Action.ReadyForReview -> bar.pullRequest?.let { writePullRequest(it, null) }
                                                action == SessionInfoBar.Action.AutoDeliver -> autoDeliveryStartOpen = true
                                                else -> sendText(bar.prompt(action, prompts), emptyList(), emptyList())
                                            }
                                        },
                                        onCopied = { coroutines.launch { snackbar.showSnackbar(it) } },
                                        // Every GitHub PR opens the PR panel, as transcript links do; another provider opens in the browser.
                                        onOpenLink = { link ->
                                            val target = link.repository?.let { repo -> link.number?.let { PullRequestLink(repo, it) } }
                                            if (target != null) linkedPullRequest = target else runCatching { browser.openUri(link.url) }
                                        },
                                        onUnlink = { url ->
                                            coroutines.launch {
                                                try {
                                                    repository.unlinkPullRequest(scope, id, url)
                                                } catch (cancelled: CancellationException) {
                                                    throw cancelled
                                                } catch (_: Exception) {
                                                    snackbar.currentSnackbarData?.dismiss()
                                                    snackbar.showSnackbar(unlinkFailed)
                                                }
                                            }
                                        },
                                    )
                                }
                                val modelName = resolvedConfig.chipModelName ?: selectedName
                                val displayEffort = resolvedConfig.chipEffortLabel
                                val displayModeId = resolvedConfig.mode.valueOrNull
                                val displayModeLabel = resolvedConfig.mode.labelOrNull
                                if (syncOverflow) Text(
                                    stringResource(R.string.chat_notice_sync_stopped),
                                    style = LodyTheme.typography.footnote,
                                    color = LodyTheme.colors.textSecondary,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.xs).testTag("session-sync-stopped-notice"),
                                )
                                if (queueRows.isNotEmpty()) {
                                    ChatQueueSheet(
                                        items = queueRows,
                                        canMutate = canMutateQueue && !queueBusy,
                                        running = running || runningTurn != null,
                                        canSteerNow = controlReady && liveStatus != null && runningTurn != null && !queueBusy && !context.readOnly,
                                        nativeSteerAvailable = capability?.steer == true && switchTarget == null,
                                        interruptTurnId = runningTurn.takeIf { canMutateQueue && controlReady && !queueBusy && !stopping },
                                        editingCid = queueEdit?.cid,
                                        steeringId = steeringQueueId,
                                        onAction = handleQueueAction,
                                    )
                                }
                                cloudInfo?.takeIf { it.displayState != CloudMachineDisplayState.AWAKE }?.let { activeCloud ->
                                    CloudMachineComposerStrip(
                                        info = activeCloud,
                                        wakeBusy = cloudWakeBusy,
                                        onWake = wakeSessionCloudMachine,
                                        modifier = Modifier.padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.xs),
                                    )
                                }
                                ChatComposer(
                                    field,
                                    usageProvider = {
                                        val currentUsage = usageState.value
                                        if (composerConfig.edits.model.isEdited && modelId != currentUsage?.modelId) currentUsage?.copy(quota = null) else currentUsage
                                    },
                                    onPromptChange = { if (it.text.length <= 32000) { field = app.lody.android.chat.MentionPresentation.edit(field, it); prompt = field.text } },
                                    onFocusChange = { composerFocused = it },
                                    focusRequester = composerFocusRequester,
                                    referencePresentation = mentions.presentation(LodyTheme.colors.accentOnSubtle, LodyTheme.colors.accentSubtle),
                                    enabled = canEdit,
                                    sending = outboxSending,
                                    agentCliType = turnSession?.cliType,
                                    agentType = turnSession?.agentType,
                                    onRevertSwitch = if (staged == null) null else ({ composerConfig = composerConfig.onAgentSwitched() }),
                                    roleEmoji = activeRole?.role?.emoji,
                                    roleName = activeRole?.role?.name,
                                    agentName = context.bot?.name?.takeIf { it.isNotBlank() } ?: selectedName.takeIf { it.isNotBlank() },
                                    face = listOfNotNull(modelName, displayEffort),
                                    mode = displayModeId,
                                    modeLabel = displayModeLabel,
                                    plan = resolvedConfig.planOn == true,
                                    fast = resolvedConfig.fastOn == true,
                                    onRunConfig = if (session != null) ({ runConfig = true }) else null,
                                    stoppable = runningTurn != null && controlReady && !syncOverflow,
                                    stopping = stopping,
                                    attachments = attachments,
                                    onPickPhotos = {
                                        photoPicker.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                                    },
                                    onPickFiles = { filePicker.launch(arrayOf("*/*")) },
                                    mcp = if (queueEdit != null) null else composerMcpState,
                                    onToggleMcpServer = { serverId ->
                                        composerConfig = composerConfig.pickMcp(SessionMcpSelection.toggled(selectedMcpIds, serverId))
                                    },
                                    onRemoveAttachment = { removed ->
                                        val dropped = attachments.filter { it.id == removed }
                                        attachmentImports?.let { dir -> coroutines.launch(Dispatchers.IO) { SessionAttachmentUploads.discard(dropped, dir) } }
                                        attachments = attachments.filterNot { it.id == removed }
                                    },
                                    quotes = quotes,
                                    onOpenQuote = { card -> quoteEditor = QuoteEditing(card.id, card.snapshot, card.comment) },
                                    onRemoveQuote = { removed -> quotes = quotes.filterNot { it.id == removed } },
                                    onSend = send,
                                    onStop = stop,
                                    queueEdit = queueEdit,
                                    queueDeleteEnabled = queueEditDeleteAllowed,
                                    onDeleteQueueEdit = deleteQueueEdit,
                                    onCancelQueueEdit = cancelQueueEdit,
                                    onRemoveKeptAttachment = { editId ->
                                        queueEdit = queueEdit?.let { current ->
                                            current.copy(keptAttachments = current.keptAttachments.filterNot { it.editId == editId })
                                        }
                                    },
                                    onSaveQueueEdit = saveQueueEdit,
                                    promptSuggestion = promptSuggestion,
                                    onApplyPromptSuggestion = { suggestion ->
                                        val accepted = suggestion.value
                                        val next = androidx.compose.ui.text.input.TextFieldValue(
                                            text = accepted,
                                            selection = androidx.compose.ui.text.TextRange(accepted.length),
                                        )
                                        field = next
                                        prompt = next.text
                                        runCatching { composerFocusRequester.requestFocus() }
                                    },
                                )
                            }
                            // Docked between the prompt and the keyboard; rows never take focus, so the keyboard stays.
                            MentionDock(mentions, field, active = composerFocused && canSend, loadShortcut = { shortcutId -> repository.shortcut(scope, shortcutId) }, height = { mentionDockHeight.value }) { next -> field = next; prompt = next.text }
                        }
                    }
                }
            }
            val todayAddedText = stringResource(R.string.today_added_toast)
            val todayOpenAction = stringResource(R.string.today_open_action)
            val todayAddFailedText = stringResource(R.string.today_error_add_failed)
            val todayE2eeBlockedText = stringResource(R.string.today_e2ee_blocked_toast)
            val triggerAddToToday: (() -> Unit)? = if (onAddToToday != null && !isDraftTab && context.session?.archived != true && context.session?.isTabClosed != true && !creationUnconfirmed && isPlaintextWorkspace) {
                {
                    coroutines.launch {
                        try {
                            onAddToToday()
                            val result = snackbar.showSnackbar(
                                message = todayAddedText,
                                actionLabel = if (onOpenToday != null) todayOpenAction else null,
                                duration = androidx.compose.material3.SnackbarDuration.Short,
                            )
                            if (result == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                                onOpenToday?.invoke()
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (e: app.lody.android.auth.AuthFailure) {
                            snackbar.showSnackbar(if (e.message == "workspace_e2ee_unsupported") todayE2eeBlockedText else todayAddFailedText)
                        } catch (_: Exception) {
                            snackbar.showSnackbar(todayAddFailedText)
                        }
                    }
                }
            } else null
            // The More menu's session actions (iOS `sessionMenuItems`): rename, Change owner, Copy,
            // Share, archive and delete, plus the workspace-changes entry. Draft Tabs and read-only
            // members get only the rows the conversation allows.
            var renameOpen by remember(scope, id) { mutableStateOf(false) }
            var deleteOpen by remember(scope, id) { mutableStateOf(false) }
            val workspaceSlug = accountState.account?.workspaces?.firstOrNull { it.id == scope.workspaceId }?.slug
            val canManageMore = !isDraftTab && !creationUnconfirmed && context.session != null && !context.readOnly
            // The runtime deletes the conversation and its direct Tabs (not separately opened sessions)
            // and refuses while any of them still runs; the catalog check keeps the dialog from failing late.
            val deleteTargets = remember(context.relatedSessions, id) {
                context.relatedSessions.filter { it.id == id || it.parentSessionId == id }
            }
            val deleteIds = remember(deleteTargets, id) { deleteTargets.map { it.id }.ifEmpty { listOf(id) } }
            val deleteBlocked = deleteTargets.any { !it.archived && it.status !in MoreDeletableStatuses }
            val owners = remember(members, session?.userId) {
                members.values.sortedBy { it.name.lowercase() }.map {
                    OwnerChoice(it.id, it.name.ifBlank { it.id }, it.id == session?.userId, it.image)
                }
            }
            val reviewable = !isDraftTab && !creationUnconfirmed && context.session?.archived != true &&
                context.session?.projectId?.let { it.indexOf(":local:") > 0 || it.startsWith("github:") } == true
            val currentBranch = session?.branchName?.trim().orEmpty()
            val copyBaseBranch = session?.baseBranch?.trim().orEmpty()
                .takeIf { it.isNotEmpty() && currentBranch.isNotEmpty() && it != currentBranch }
            val copyMenu = CopyMenu(
                onBaseBranch = copyBaseBranch?.let { base ->
                    {
                        copyToClipboard(base)
                        coroutines.launch { snackbar.showSnackbar(resources.getString(R.string.session_copy_base_branch_copied)) }
                    }
                },
                baseBranch = copyBaseBranch,
                onPath = {
                    coroutines.launch {
                        try {
                            val path = repository.workspacePath(scope, id)?.trim().orEmpty()
                            if (path.isEmpty()) snackbar.showSnackbar(resources.getString(R.string.session_copy_path_unavailable))
                            else {
                                copyToClipboard(path)
                                snackbar.showSnackbar(resources.getString(R.string.session_copy_path_copied))
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            snackbar.showSnackbar(resources.getString(R.string.session_copy_path_failed))
                        }
                    }
                },
                onMarkdown = {
                    coroutines.launch { copyConversationMarkdown(throughMessageId = null) }
                },
                onUrl = {
                    coroutines.launch {
                        val link = SessionLinks.url(workspaceSlug, id)
                        if (link == null) snackbar.showSnackbar(resources.getString(R.string.session_copy_link_failed))
                        else {
                            copyToClipboard(link)
                            snackbar.showSnackbar(resources.getString(R.string.session_copy_url_copied))
                        }
                    }
                },
                onDeeplink = {
                    coroutines.launch {
                        val link = SessionLinks.deeplink(id, scope.workspaceId)
                        if (link == null) snackbar.showSnackbar(resources.getString(R.string.session_copy_link_failed))
                        else {
                            copyToClipboard(link)
                            snackbar.showSnackbar(resources.getString(R.string.session_copy_deeplink_copied))
                        }
                    }
                },
            )
            val activeHolds = app.lody.android.home.LocalHomeOptimisticHolds.current
            val moreActions = MoreActions(
                archived = context.session?.archived == true,
                onWorkspaceChanges = if (reviewable) ({ workspaceChangesScope = DiffScope.Branch }) else null,
                onFind = if (!isDraftTab && context.session?.isTabClosed != true) openFind else null,
                onRename = if (canManageMore && context.session?.archived != true) ({ renameOpen = true }) else null,
                owners = owners,
                onChangeOwner = if (canManageMore && context.session?.archived != true) ({ userId ->
                    coroutines.launch {
                        try {
                            repository.setOwner(scope, id, userId)
                            snackbar.showSnackbar(resources.getString(R.string.session_owner_changed, members[userId]?.name ?: userId))
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            snackbar.showSnackbar(resources.getString(R.string.session_owner_failed))
                        }
                    }
                }) else null,
                copy = copyMenu.takeUnless { isDraftTab },
                onShareConversation = if (isDraftTab) null else ({
                    val link = SessionLinks.url(workspaceSlug, id)
                    if (link == null) coroutines.launch { snackbar.showSnackbar(resources.getString(R.string.session_copy_link_failed)) }
                    else {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
                        appContext.startActivity(
                            Intent.createChooser(send, resources.getString(R.string.session_share_conversation))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                }),
                onArchive = if (canManageMore) ({
                    val next = context.session?.archived != true
                    coroutines.launch(start = CoroutineStart.UNDISPATCHED) {
                        val ok = activeHolds.runArchive(id, next, context.relatedSessions) {
                            repository.setArchived(scope, id, next)
                        }
                        snackbar.showSnackbar(resources.getString(when {
                            next && ok -> R.string.home_archived_done
                            next -> R.string.home_archive_failed
                            ok -> R.string.home_unarchived
                            else -> R.string.home_unarchive_failed
                        }))
                    }
                }) else null,
                onDelete = if (canManageMore) ({
                    coroutines.launch {
                        val userId = context.me?.id
                        fun role() = app.lody.android.auth.WorkspaceRole.parse(members[userId]?.role)
                        fun allowed() = app.lody.android.home.canPermanentlyDelete(context.relatedSessions, id, userId, role())
                        // A role not loaded yet, or changed since, must not refuse an admin: read it again first.
                        if (!allowed()) application.members.observe(scope).collect { members = it }
                        when {
                            !allowed() -> snackbar.showSnackbar(resources.getString(if (role() == null) R.string.session_delete_failed else R.string.session_delete_denied))
                            deleteBlocked -> snackbar.showSnackbar(resources.getString(R.string.session_delete_busy))
                            else -> deleteOpen = true
                        }
                    }
                }) else null,
            )
            // Drawn after the bottom dock so `ChatHeader` stays above `pageBottomFade()` on cramped viewports.
            ChatHeader(context.title, context.tabs, context.closedTabs, id, false, changingTab, onBack, onSelectTab, createTab, changeTab, context.machineName, machineOnline, loadMachine,
                cloudInfo = cloudInfo, cloudWakeBusy = cloudWakeBusy, onWakeCloudMachine = wakeSessionCloudMachine,
                onBrowseFiles = if (!isDraftTab && ProjectFiles.browsable(context.session, creationUnconfirmed)) ({ browsingFiles = true }) else null,
                previews = previewMenu.takeIf { !isDraftTab && context.session?.archived != true && context.session?.isTabClosed != true && !creationUnconfirmed && isPlaintextWorkspace },
                onAutomationSettings = if (automationSupported) ({ automationSettingsOpen = true; automationController.refreshNow(includeSettings = true) }) else null,
                status = statusMenu.takeUnless { isDraftTab || isBotConversation || context.hostBot != null },
                onShareImage = if (!isDraftTab && context.session?.archived != true && context.session?.isTabClosed != true && !creationUnconfirmed && isPlaintextWorkspace && !selectingForShare) startShareImage else null,
                shareBusy = shareLoading,
                onAddToToday = triggerAddToToday,
                actions = moreActions,
                leadingAction = leadingAction,
                bot = context.bot,
                hostBot = context.hostBot,
                botHostedSessions = context.botHostedSessions,
                onOpenHostedSession = onOpenHostedSession)
            androidx.compose.animation.AnimatedVisibility(
                visible = findController.open,
                enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(200)) +
                    androidx.compose.animation.expandVertically(androidx.compose.animation.core.tween(200)),
                exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(150)) +
                    androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.tween(150)),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(top = headerRoom),
            ) {
                ChatFindBar(
                    controller = findController,
                    onDismiss = closeFind,
                    modifier = Modifier.onSizeChanged { findBarHeightPx = it.height },
                )
            }
            if (creationNotice != null) {
                Text(creationNotice,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = top).padding(horizontal = TranscriptMargin),
                    style = LodyTheme.typography.footnote, color = colors.textSecondary)
            }
            if (renameOpen && context.session != null) {
                val targetSession = context.session
                RenameSessionDialog(
                    target = RenameSessionTarget(
                        id = targetSession.id,
                        title = context.title,
                        machineId = targetSession.machineId,
                        archived = targetSession.archived,
                    ),
                    machineOnline = machineOnline,
                    machineCapabilities = context.machineCapabilities,
                    onGenerateTitle = { sessionId -> repository.generateSessionTitle(scope, sessionId) },
                    onDismiss = { renameOpen = false },
                    onSave = { nextTitle ->
                        renameOpen = false
                        coroutines.launchSessionRename(snackbar, resources.getString(R.string.session_rename_failed)) {
                            repository.rename(scope, targetSession.id, nextTitle)
                        }
                    },
                )
            }
            ChatAutomationAndDeleteDialogs(
                scope = scope,
                id = id,
                context = context,
                session = session,
                repository = repository,
                application = application,
                automationSupported = automationSupported,
                automationNotes = automationNotes,
                automationState = automationState,
                automationController = automationController,
                selectedAutomationNoteId = selectedAutomationNoteId,
                onSelectedAutomationNoteIdChange = { selectedAutomationNoteId = it },
                automationSettingsOpen = automationSettingsOpen,
                onAutomationSettingsOpenChange = { automationSettingsOpen = it },
                autoDeliveryStartOpen = autoDeliveryStartOpen,
                onAutoDeliveryStartOpenChange = { autoDeliveryStartOpen = it },
                deleteOpen = deleteOpen,
                onDeleteOpenChange = { deleteOpen = it },
                deleteIds = deleteIds,
                onOpenPullRequest = { linkedPullRequest = it },
                onSelectTab = onSelectTab,
                onBack = onBack,
                snackbar = snackbar,
            )
        }
    }
    }
    if (sharePreviewOpen && shareSelectionData != null && selectedShareMessages.isNotEmpty()) {
        val currentShareData = shareSelectionData!!
        ChatShareImageSheet(
            shareData = currentShareData,
            selectedMessages = selectedShareMessages,
            fallbackAgentName = options?.agents?.firstOrNull { it.id == session?.agentConfigId }?.name ?: agentName.takeIf { it.isNotBlank() },
            canProceed = {
                activeShareScope == (scope to id) &&
                    runCatching { application.account.requirePlaintext(scope) }.isSuccess
            },
            onDismiss = { sharePreviewOpen = false },
            onCompleted = {
                sharePreviewOpen = false
                shareSelectionData = null
                shareSelectedIds = emptySet()
            },
        )
    }
    sessionFiles.preview?.let { target ->
        key(target.ref) { SessionFileAttachmentSheet(target, sessionFiles) { sessionFiles.preview = null } }
    }
    sessionFiles.videoPreview?.let { ref ->
        key(ref) {
            SessionVideoPlayer(
                target = VideoPlayerTarget.Remote(ref),
                opener = sessionFiles,
                onDismiss = { sessionFiles.videoPreview = null },
            )
        }
    }
    localVideoPlayer?.let { target ->
        key(target) {
            SessionVideoPlayer(
                target = target,
                opener = null,
                onDismiss = { localVideoPlayer = null },
            )
        }
    }
    ChatQueueAndQuoteSheets(
        quoteEditor = quoteEditor,
        onQuoteEditorChange = { quoteEditor = it },
        quotes = quotes,
        onQuotesChange = { quotes = it },
        inspectingQueued = inspectingQueued,
        onInspectingQueuedChange = { inspectingQueued = it },
        options = options,
        session = session,
        agentName = agentName,
        roleItems = roleItems,
        capability = capability,
        resolvedConfig = resolvedConfig,
        members = members,
        context = context,
        canMutateQueue = canMutateQueue,
        queueBusy = queueBusy,
        queueEditActive = queueEdit != null,
        visibleQueuedMessages = visibleQueuedMessages,
        onEditQueued = { item, pos -> handleQueueAction(QueueRowAction.Edit(item, pos)) },
    )
    if (runConfig && session != null) {
        ModalBottomSheet(
            onDismissRequest = { runConfig = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = colors.bgBase,
        ) {
            val agentOptions = sessionAgentPickerOptions(
                selectable = agentSelectable,
                machineAgents = machineAgents,
                currentAgentId = resolvedAgentConfigId,
                fallbackName = selectedName,
                fallbackCliType = session.cliType.orEmpty(),
                fallbackAgentType = session.agentType.orEmpty(),
            )
            app.lody.android.create.ComposerRunConfigSheet(
                showRole = roles != null,
                roleItems = roleItems,
                activeRoleId = activeRole?.role?.id,
                agentOptions = agentOptions,
                agentLocked = !agentSelectable,
                capability = capability,
                modelId = resolvedConfig.model.valueOrNull,
                modelLabel = resolvedConfig.model.labelOrNull,
                effortId = resolvedConfig.effort.valueOrNull,
                efforts = capability?.effortsFor(resolvedConfig.model.valueOrNull, optionValues).orEmpty(),
                modeId = resolvedConfig.mode.valueOrNull,
                modeOptions = resolvedConfig.modeOptions,
                extraSelectValues = resolvedConfig.extraSelects.mapValues { (_, field) -> field.valueOrNull },
                planOn = resolvedConfig.planOn,
                fastOn = resolvedConfig.fastOn,
                extraBooleans = resolvedConfig.extraBooleans,
            ) { action ->
                when (action) {
                    is app.lody.android.create.ComposerRunConfigAction.PickRole -> pickRole(action.roleId)
                    is app.lody.android.create.ComposerRunConfigAction.PickAgent -> pickAgent(action.agentId)
                    is app.lody.android.create.ComposerRunConfigAction.PickModel ->
                        composerConfig = composerConfig.edit { it.withModel(action.modelId, resolvedConfig.effort.valueOrNull, capability) }
                    is app.lody.android.create.ComposerRunConfigAction.PickEffort ->
                        composerConfig = composerConfig.edit { it.withEffort(action.effort, capability) }
                    is app.lody.android.create.ComposerRunConfigAction.PickMode ->
                        composerConfig = composerConfig.edit { it.withMode(action.modeId, resolvedConfig.modeConfigId) }
                    is app.lody.android.create.ComposerRunConfigAction.TogglePlan ->
                        capability?.planValue(action.on)?.let { (key, setting) ->
                            composerConfig = composerConfig.edit { it.withOption(key, setting) }
                        }
                    is app.lody.android.create.ComposerRunConfigAction.ToggleFast ->
                        capability?.fastValue(action.on, modelId)?.let { (key, setting) ->
                            composerConfig = composerConfig.edit { it.withOption(key, setting) }
                        }
                    is app.lody.android.create.ComposerRunConfigAction.PickOption ->
                        composerConfig = composerConfig.edit { it.withOption(action.optionId, action.value) }
                    is app.lody.android.create.ComposerRunConfigAction.ToggleOption ->
                        composerConfig = composerConfig.edit { it.withOption(action.optionId, action.on) }
                    // The conversation sheet offers no agent refresh.
                    app.lody.android.create.ComposerRunConfigAction.RefreshAgent -> Unit
                }
            }
        }
    }
}

/**
 * The composer's next creation options: an unknown-presence answer is not new knowledge and must
 * not replace what an earlier read or the device cache found, and an answer that lost this
 * conversation's capability keeps the earlier choices. The run-config sheet builds Agent, Model,
 * Reasoning and Mode from these, so an empty answer would lock Agent and hide Model.
 */
internal fun nextComposerOptions(
    previous: CreationOptions?,
    value: CreationOptions,
    machineId: String,
    cliType: String?,
    agentType: String?,
    agentConfigId: String?,
): CreationOptions? {
    if (value.availability == "unknown") return previous
    if (previous == null) return value
    val found = value.capability(machineId, cliType, agentType, agentConfigId)
    val earlier = previous.capability(machineId, cliType, agentType, agentConfigId)
    return if (found != null || earlier == null) value else previous
}

/**
 * Draft Tabs and supported conversations list this computer’s online agents.
 * Preserve an offline current agent as a disabled selected entry.
 */
internal fun sessionAgentPickerOptions(
    selectable: Boolean,
    machineAgents: List<app.lody.android.runtime.CreationAgent>,
    currentAgentId: String?,
    fallbackName: String,
    fallbackCliType: String,
    fallbackAgentType: String,
): List<app.lody.android.create.PickerOption> {
    if (!selectable || machineAgents.isEmpty()) {
        return listOf(
            app.lody.android.create.PickerOption(
                currentAgentId ?: "",
                fallbackName,
                selected = true,
                agent = fallbackCliType to fallbackAgentType,
            ),
        )
    }
    val onlineOptions = machineAgents.map {
        app.lody.android.create.PickerOption(
            it.id,
            it.name,
            selected = it.id == currentAgentId,
            agent = it.cliType to it.agentType,
        )
    }
    if (onlineOptions.any { it.selected }) return onlineOptions
    return listOf(
        app.lody.android.create.PickerOption(
            currentAgentId ?: "",
            fallbackName,
            selected = true,
            disabled = true,
            agent = fallbackCliType to fallbackAgentType,
        ),
    ) + onlineOptions
}

/** Copy for the runtime's billing refusals; nothing was written for any of them. */
internal fun quotaFailure(reason: String?): Int? = when (reason) {
    "free_session_limit_reached" -> R.string.create_free_session_limit_reached
    "workspace_payment_required" -> R.string.chat_workspace_payment_required
    else -> null
}

/** Copy for a new chat's first turn or creation refused for an explicit reason that names its cause. */
internal fun creationFailure(reason: String?): Int? = when (reason) {
    "mcp_catalog_unavailable" -> R.string.chat_error_mcp_catalog
    "mcp_connection_missing" -> R.string.chat_error_mcp_connection
    "metadata_not_ready", "machine_not_ready", "connection_switched" -> R.string.files_error_not_ready
    else -> null
}

private fun captureAcceptedPendingReply(
    record: SessionOutbox.Record?,
    current: AcceptedPendingReply?,
    busyNow: Boolean,
): AcceptedPendingReply? {
    val activeSent = record?.takeIf {
        it.creation == null && it.phase == "sent" && it.rpcAccepted == true && !it.guide
    } ?: return current
    if (current?.turnId == activeSent.turnId) return current
    val startMs = parseIsoEpochMs(activeSent.at) ?: 0L
    return AcceptedPendingReply(
        turnId = activeSent.turnId,
        startedAtMs = startMs,
        acceptedAtMs = activeSent.acceptedAtMs ?: startMs.takeIf { it > 0L },
        sawBusy = busyNow,
    )
}

/**
 * The session does not exist yet: the runtime has not answered `created`. Once it has, the record
 * drops its creation (iOS `dropCreation`) and `Record.blocksInput` alone gates input.
 */
internal fun creationPending(record: SessionOutbox.Record?): Boolean =
    record?.creation != null

private val RunningStatuses = setOf("running", "initializing", "processing", "in_progress", "queued", "requestPermission", "waiting")

/**
 * The transcript's running agent turn: only the last agent entry decides it (iOS
 * `SessionTranscriptFacts`). A finished entry clears it, a system row never hides it, and an
 * unfinished entry counts even before its first item.
 */
internal fun assistantTurnFacts(messages: List<SessionMessage>): Pair<Boolean, String?> {
    var streaming = false
    var runningTurn: String? = null
    for (message in messages) {
        if (message.role != "assistant") continue
        streaming = message.streaming
        runningTurn = message.id.takeIf { message.streaming }
    }
    return streaming to runningTurn
}

private const val UncommittedCacheTtlMs = 5_000L

/** The conversation page's Status view actions; [tier] decides which apply. */
internal class StatusMenu(val later: Boolean, val settle: Boolean, val focus: Boolean, val onLater: () -> Unit, val onSettle: () -> Unit, val onFocus: () -> Unit)

/**
 * Matches iOS `SessionController+Send.connection(_:)` and `ChatOverlay.slot(connection:liveStatus:)`:
 * hidden while live or inside the 4 s grace window, and `"connecting"` while auto-reconnecting
 * from a disconnected status or once the grace window elapses (never a tap-to-resync state).
 */
internal fun chatConnectionOverlaySlot(
    closedOrDraft: Boolean,
    status: String,
    connectingShown: Boolean,
    overflow: Boolean = false,
): String? = when {
    closedOrDraft || overflow -> null
    status == "live" -> null
    status in ChatDisconnectedStatuses -> "connecting"
    connectingShown -> "connecting"
    else -> null
}

/** Isolates live token/quota usage reads so streaming usage updates never recompose `ChatScreen` or `ChatComposer`. */
@Composable
private fun ChatAutomationAndDeleteDialogs(
    scope: app.lody.android.runtime.RuntimeScope,
    id: String,
    context: ChatContext,
    session: app.lody.android.runtime.CatalogSession?,
    repository: ChatRepository,
    application: app.lody.android.LodyApplication,
    automationSupported: Boolean,
    automationNotes: List<AutomationNoteItem>,
    automationState: SessionAutomationController.State,
    automationController: SessionAutomationController,
    selectedAutomationNoteId: String?,
    onSelectedAutomationNoteIdChange: (String?) -> Unit,
    automationSettingsOpen: Boolean,
    onAutomationSettingsOpenChange: (Boolean) -> Unit,
    autoDeliveryStartOpen: Boolean,
    onAutoDeliveryStartOpenChange: (Boolean) -> Unit,
    deleteOpen: Boolean,
    onDeleteOpenChange: (Boolean) -> Unit,
    deleteIds: List<String>,
    onOpenPullRequest: (PullRequestLink) -> Unit,
    onSelectTab: (String) -> Unit,
    onBack: () -> Unit,
    snackbar: SnackbarHostState,
) {
    val colors = LodyTheme.colors
    val browser = androidx.compose.ui.platform.LocalUriHandler.current
    val resources = LocalContext.current.resources
    val coroutines = rememberCoroutineScope()
    val selectedAutomationNote = selectedAutomationNoteId?.let { targetId ->
        automationNotes.firstOrNull { it.id == targetId }
    }
    if (selectedAutomationNote != null) {
        AutomationDetailSheet(
            note = selectedAutomationNote,
            settings = automationState.settings,
            supported = automationSupported,
            canMutate = !context.readOnly,
            busy = automationState.busy,
            clockMs = automationController.clockMs,
            onDismiss = { onSelectedAutomationNoteIdChange(null) },
            onOpenPullRequest = { url ->
                val parsed = PullRequestLink.parse(url)
                if (parsed != null) onOpenPullRequest(parsed) else runCatching { browser.openUri(url) }
            },
            onUpdateAutoDeliver = { options ->
                if (options == null) onSelectedAutomationNoteIdChange(null)
                automationController.setAutoDeliver(options)
            },
            onCancelWait = { waitId ->
                onSelectedAutomationNoteIdChange(null)
                automationController.cancelWait(waitId)
            },
            onResume = if (automationSupported && !context.readOnly) ({
                onSelectedAutomationNoteIdChange(null)
                automationController.resumeCollaboration()
            }) else null,
            onOpenSettings = if (automationSupported) ({
                onAutomationSettingsOpenChange(true)
                automationController.refreshNow(includeSettings = true)
            }) else null,
        )
    }
    if (automationSettingsOpen && automationSupported) {
        AutomationSettingsSheet(
            settings = automationState.settings,
            unavailable = automationState.settingsUnavailable,
            canMutate = !context.readOnly,
            busy = automationState.busy,
            recoverCapacitySupported = context.quotaRecoverySupported,
            onDismiss = { onAutomationSettingsOpenChange(false) },
            onConfigure = { patch -> automationController.configure(patch) },
        )
    }
    if (autoDeliveryStartOpen && automationSupported && !context.readOnly) {
        val openPullRequests = remember(session) { AutomationPresentation.openPullRequestOptions(session) }
        AutoDeliveryStartSheet(
            openPullRequests = openPullRequests,
            busy = automationState.busy,
            onDismiss = { onAutoDeliveryStartOpenChange(false) },
            onStart = { options ->
                onAutoDeliveryStartOpenChange(false)
                automationController.setAutoDeliver(options)
            },
        )
    }
    if (deleteOpen) {
        val message = if (deleteIds.size > 1) {
            val children = deleteIds.size - 1
            resources.getQuantityString(R.plurals.session_delete_with_tabs, children, context.title, children)
        } else {
            resources.getString(R.string.session_delete_message, context.title)
        }
        AlertDialog(
            onDismissRequest = { onDeleteOpenChange(false) },
            title = { Text(stringResource(R.string.session_delete_title)) },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = {
                    onDeleteOpenChange(false)
                    coroutines.launch {
                        try {
                            repository.delete(scope, id, deleteIds)
                            application.sessionOutbox.dismiss(scope, deleteIds.toSet())
                            val parent = SessionRelations.afterDelete(context.session, context.relatedSessions)
                            if (parent != null) onSelectTab(parent.id) else onBack()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            snackbar.showSnackbar(resources.getString(R.string.session_delete_failed))
                        }
                    }
                }) { Text(stringResource(R.string.session_delete_action), color = colors.dangerDefault) }
            },
            dismissButton = { TextButton(onClick = { onDeleteOpenChange(false) }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}

@Composable
private fun ChatQueueAndQuoteSheets(
    quoteEditor: QuoteEditing?,
    onQuoteEditorChange: (QuoteEditing?) -> Unit,
    quotes: List<MessageQuoteCard>,
    onQuotesChange: (List<MessageQuoteCard>) -> Unit,
    inspectingQueued: QueuedMessage?,
    onInspectingQueuedChange: (QueuedMessage?) -> Unit,
    options: CreationOptions?,
    session: app.lody.android.runtime.CatalogSession?,
    agentName: String,
    roleItems: List<app.lody.android.create.CreateSessionModel.RoleItem>,
    capability: CreationCapability?,
    resolvedConfig: ResolvedSessionComposerConfig,
    members: Map<String, app.lody.android.auth.WorkspaceMember>,
    context: ChatContext,
    canMutateQueue: Boolean,
    queueBusy: Boolean,
    queueEditActive: Boolean,
    visibleQueuedMessages: List<QueuedMessage>,
    onEditQueued: (QueuedMessage, Int) -> Unit,
) {
    quoteEditor?.let { editing ->
        key(editing) {
            QuoteSheet(
                editing.snapshot, editing.comment, editing.cardId != null,
                onDismiss = { onQuoteEditorChange(null) },
                onSave = { comment ->
                    onQuotesChange(
                        if (editing.cardId == null) quotes + MessageQuoteCard(UUID.randomUUID().toString(), editing.snapshot, comment)
                        else quotes.map { if (it.id == editing.cardId) it.copy(comment = comment) else it },
                    )
                    onQuoteEditorChange(null)
                },
                onRemove = {
                    onQuotesChange(quotes.filterNot { it.id == editing.cardId })
                    onQuoteEditorChange(null)
                },
            )
        }
    }
    inspectingQueued?.let { item ->
        val runConfigLabels = app.lody.android.runtime.rememberRunConfigLabels()
        val rc = item.runConfig
        val rcModelId = rc?.modelId
        val rcModeId = rc?.modeId
        val summary = DescribedQueuedRunConfig(
            agentLabel = options?.agents?.firstOrNull { it.id == session?.agentConfigId }?.name ?: agentName.takeIf { it.isNotBlank() },
            roleName = rc?.agentRoleId?.let { rid -> roleItems.firstOrNull { it.role.id == rid }?.role?.name ?: rid },
            modelLabel = rcModelId?.let { mid -> capability?.models?.firstOrNull { it.id == mid }?.name ?: mid },
            reasoningLabel = rc?.effort?.takeIf { !it.equals("default", ignoreCase = true) }?.let { capability?.effortLabel(it, runConfigLabels) ?: runConfigLabels.effort(it) },
            modeLabel = rcModeId?.let { mid -> resolvedConfig.modeOptions.firstOrNull { it.id == mid }?.name ?: runConfigLabels.mode(capability, mid, mid) },
            planOn = rc?.configOptionValues?.let { capability?.planOn(it) == true } ?: false,
            fastOn = rc?.configOptionValues?.let { capability?.fastOn(it, rcModelId) == true } ?: false,
        )
        val senderName = item.userId?.let { uid -> members[uid]?.name?.takeIf { it.isNotBlank() } }
            ?: item.userName?.takeIf { it.isNotBlank() }
            ?: item.userId?.takeIf { it == context.me?.id }?.let { context.me?.name }
        QueuedMessageDetailsSheet(
            item = item,
            senderName = senderName,
            summary = summary,
            editDisabled = !canMutateQueue || queueBusy || queueEditActive || item.isEditing || item.steering,
            onDismiss = { onInspectingQueuedChange(null) },
            onEdit = {
                val idx = visibleQueuedMessages.indexOfFirst { it.cid == item.cid }
                if (idx >= 0) onEditQueued(item, idx + 1)
            },
        )
    }
}

@Composable
private fun ScopedSessionUsageButton(
    usage: app.lody.android.runtime.SessionUsage?,
    usageProvider: (() -> app.lody.android.runtime.SessionUsage?)?,
) {
    SessionUsageButton(usageProvider?.invoke() ?: usage)
}

/** Isolates `entriesState` reads and sender projection to the transcript slot so streaming ticks never recompose `ChatScreen`. */
@Composable
private fun ScopedTranscriptSlot(
    entriesProvider: () -> List<ChatEntry>,
    currentSessionId: String,
    relatedSessions: List<CatalogSession>,
    roles: List<AgentRole>?,
    authorsByMessage: Map<String, String?>,
    members: Map<String, app.lody.android.auth.WorkspaceMember>,
    me: Account?,
    memberLabel: String,
    pendingEntries: List<ChatEntry.User>,
    forgotten: Set<String>,
    unconfirmedTurnIds: Set<String>,
    optimisticLiveTurnId: String?,
    content: @Composable (List<ChatEntry>) -> Unit,
) {
    val entries = entriesProvider()
    val untitledLabel = stringResource(R.string.chat_settled_untitled)
    val all = remember(
        entries, currentSessionId, relatedSessions, roles, untitledLabel,
        authorsByMessage, members, me, memberLabel, pendingEntries, forgotten, unconfirmedTurnIds, optimisticLiveTurnId,
    ) {
        val base = ArrayList<ChatEntry>(entries.size + pendingEntries.size)
        for (entry in entries) {
            if (entry is ChatEntry.User) {
                if (entry.delivery == Delivery.Unknown && entry.id in forgotten) continue
                // A partially synced or older revision must not displace
                // a local body or create two rows with the same turn key.
                if (pendingEntries.any { it.id == entry.id }) continue
                val delivery = if (entry.id in unconfirmedTurnIds && entry.delivery == Delivery.Sent) Delivery.Unknown else entry.delivery
                val who = if (entry.who.agent != null) {
                    entry.who
                } else {
                    val userId = authorsByMessage[entry.id]
                    senderIdentity(userId, me, members[userId ?: me?.id], memberLabel, entry.who.time)
                }
                base += if (who == entry.who && delivery == entry.delivery) entry else entry.copy(who = who, delivery = delivery)
            } else if (entry is ChatEntry.Assistant) {
                val effectiveWorking = entry.working || (optimisticLiveTurnId != null && entry.id == optimisticLiveTurnId)
                base += if (effectiveWorking == entry.working) entry else entry.copy(working = effectiveWorking)
            } else {
                base += entry
            }
        }
        base.addAll(pendingEntries)
        mergeCreatedOperationEntries(
            SettledPresentation.entries(base, currentSessionId, relatedSessions, roles, untitledLabel),
        )
    }
    content(all)
}

/**
 * Isolates tabletop `WindowInsets.ime` reads and `bottomDockHeightPx` reads to the transcript
 * surface. When `tabletop == null` (all non-tabletop postures), `WindowInsets.ime` is never read.
 * In active tabletop posture the transcript box is clamped to `topHeightDp` above the horizontal
 * crease, so its bottom padding only needs a small clearance (`LodySpacing.md`) rather than
 * double-counting the lower half and hinge height.
 */
@Composable
private fun ScopedTabletopTranscriptBox(
    tabletop: app.lody.android.home.TabletopDivision?,
    enabled: Boolean,
    bottomDockHeightPx: () -> Int,
    backdrop: LodyBackdrop?,
    content: @Composable BoxScope.(bottomInset: Dp) -> Unit,
) {
    val density = LocalDensity.current
    val activeTabletop = if (tabletop != null && enabled) {
        val imeOpen = WindowInsets.ime.getBottom(density) > 0
        tabletop.takeUnless { imeOpen }
    } else {
        null
    }
    val bottomInset = if (activeTabletop != null) {
        LodySpacing.md
    } else {
        with(density) { bottomDockHeightPx().toDp() } + LodySpacing.md
    }
    // The header, overlays and bottom dock float over this content; their glass samples it.
    Box(
        Modifier
            .then(
                if (activeTabletop != null) Modifier.fillMaxWidth().height(activeTabletop.topHeightDp.dp)
                else Modifier.fillMaxSize(),
            )
            .lodyBackdropSource(backdrop),
    ) {
        content(bottomInset)
    }
}

/** Isolates `awayFromLatest`, `scrollButton` animation state, and `overlayCrowded` from `ChatScreen`. */
@Composable
private fun ScopedTranscriptBottomOverlay(
    connectionSlot: String?,
    liveStatusLabel: String?,
    canShowScrollToLatest: Boolean,
    awayFromLatestProvider: () -> Boolean,
    overlayCrowdedProvider: () -> Boolean,
    onScrollToLatest: () -> Unit,
) {
    val colors = LodyTheme.colors
    val showScrollToLatest = canShowScrollToLatest && awayFromLatestProvider()
    val scrollButton = remember { MutableTransitionState(false) }
    scrollButton.targetState = showScrollToLatest
    if (connectionSlot != null || scrollButton.currentState || scrollButton.targetState) {
        ScopedOverlayVisibility(overlayCrowdedProvider) {
            Box(Modifier.zIndex(1f).fillMaxWidth().padding(bottom = LodySpacing.sm)) {
                if (connectionSlot != null) {
                    val statusLabel = when (connectionSlot) {
                        "connecting" -> liveStatusLabel ?: stringResource(R.string.chat_connection_connecting)
                        else -> ""
                    }
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = TranscriptMargin)
                            .lodyFloatingCapsule(surfaceAlpha = LodyOpacity.floatingSurface)
                            .padding(horizontal = LodySpacing.md, vertical = LodySpacing.xs + LodySpacing.xxs)
                            .semantics { contentDescription = statusLabel },
                    ) {
                        Text(
                            statusLabel,
                            style = LodyTheme.typography.subhead,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                // Web's round "scroll to latest" button, shown once the reader has scrolled up.
                // iOS fades it in place (ChatOverlay's CKGlassSurface, 0.3 s ease-in-out).
                androidx.compose.animation.AnimatedVisibility(
                    visibleState = scrollButton,
                    modifier = Modifier.align(Alignment.BottomEnd),
                    enter = fadeIn(tween(LodyMotion.slowMillis, easing = LodyMotion.softInOut)),
                    exit = fadeOut(tween(LodyMotion.slowMillis, easing = LodyMotion.softInOut)),
                ) {
                    LodyRoundGlassButton(
                        icon = LodyMenuIcons.ArrowDown,
                        contentDescription = stringResource(R.string.chat_scroll_latest),
                        onClick = onScrollToLatest,
                        modifier = Modifier.padding(end = TranscriptMargin),
                        visualSize = LodySize.controlSm,
                        surfaceAlpha = LodyOpacity.floatingSurface,
                    )
                }
            }
        }
    }
}

/** Isolates `overlayCrowded` reads so IME frame changes do not recompose the entire conversation screen. */
@Composable
private fun ScopedOverlayVisibility(crowded: () -> Boolean, content: @Composable () -> Unit) {
    if (!crowded()) content()
}

/** Visual inset on each side of the 40 dp back button circle inside its 48 dp touch target. */
private val BackButtonVisualInset = (LodySize.controlLg - LodySize.controlMd) / 2

/** How long a header menu waits for the keyboard to leave before opening despite it. */
private const val MoreMenuKeyboardWaitMillis = 800L

private enum class PendingHeaderMenu { More, Tabs, HostedSessions }

/** Floating header: title over the tappable machine subtitle, with conditional Tabs, Bot hosted sessions, and More. */
@Composable
internal fun BoxScope.ChatHeader(title: String, tabs: List<CatalogSession>, closedTabs: List<CatalogSession>, currentId: String, creating: Boolean, busy: String?, onBack: () -> Unit, onSelectTab: (String) -> Unit, onNewTab: () -> Unit, onChangeTab: (String, Boolean) -> Unit, machine: String = "", machineOnline: Boolean? = null, loadMachine: suspend () -> MachinePanelData = { MachinePanelData() }, cloudInfo: CloudMachineDisplayInfo? = null, cloudWakeBusy: Boolean = false, onWakeCloudMachine: (() -> Unit)? = null, onBrowseFiles: (() -> Unit)? = null, previews: PreviewMenu? = null, onAutomationSettings: (() -> Unit)? = null, status: StatusMenu? = null, onShareImage: (() -> Unit)? = null, shareBusy: Boolean = false, onAddToToday: (() -> Unit)? = null, actions: MoreActions = MoreActions(), leadingAction: app.lody.android.home.ChatLeadingAction = app.lody.android.home.ChatLeadingAction.Back, bot: ChatBotContext? = null, hostBot: ChatBotContext? = null, botHostedSessions: List<app.lody.android.home.HomeBotHostedSession> = emptyList(), onOpenHostedSession: ((String) -> Unit)? = null) {
    var expanded by remember(currentId) { mutableStateOf(false) }
    var history by remember(currentId) { mutableStateOf(false) }
    var restoringId by remember(currentId) { mutableStateOf<String?>(null) }
    var hostedMenuOpen by remember(currentId) { mutableStateOf(false) }
    var more by remember(currentId) { mutableStateOf(false) }
    var page by remember(currentId) { mutableStateOf(MorePage.Main) }
    // The last submenu kept composed while it animates out after `page` returns to Main.
    var submenuPage by remember(currentId) { mutableStateOf(MorePage.Main) }
    var pendingMenu by remember(currentId) { mutableStateOf<PendingHeaderMenu?>(null) }
    LaunchedEffect(closedTabs, busy) {
        val target = restoringId
        if (target != null && busy == null && closedTabs.none { it.id == target }) {
            expanded = false
            restoringId = null
        }
    }
    val colors = LodyTheme.colors
    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    val headerFocus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    // Both header menus are popup windows sized to the app window; while the keyboard is up
    // that window is short and panels get clipped. Let the keyboard go first, as iOS does,
    // and open once the window is full again (never swallowing the tap if it stays up).
    LaunchedEffect(pendingMenu) {
        val target = pendingMenu ?: return@LaunchedEffect
        withTimeoutOrNull(MoreMenuKeyboardWaitMillis) {
            snapshotFlow { imeInsets.getBottom(density) == 0 }.first { it }
        }
        pendingMenu = null
        when (target) {
            PendingHeaderMenu.More -> { page = MorePage.Main; more = true }
            PendingHeaderMenu.Tabs -> { history = false; expanded = true }
            PendingHeaderMenu.HostedSessions -> { hostedMenuOpen = true }
        }
    }
    BoxWithConstraints(Modifier.align(Alignment.TopStart).fillMaxWidth()) {
        val leadingReserve = when (leadingAction) {
            app.lody.android.home.ChatLeadingAction.None -> ChatTabsDefaultLeadingReserve
            app.lody.android.home.ChatLeadingAction.Back,
            is app.lody.android.home.ChatLeadingAction.SidebarToggle -> ChatTabsControlLeadingReserve
        }
        val tabsPanelWidth = chatTabsPanelWidth(
            availableWidth = maxWidth,
            leadingReserve = leadingReserve,
            trailingInset = ChatTabsDefaultTrailingInset,
        )
        Row(
            Modifier
                .fillMaxWidth()
                // The page colour stays opaque behind the title and machine line, then fades out below the
                // header so the transcript reads beneath it without colliding with the subtitle.
                .pageHeaderFade()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .padding(horizontal = LodySpacing.sm, vertical = LodySpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
        ) {
            when (leadingAction) {
                is app.lody.android.home.ChatLeadingAction.SidebarToggle -> app.lody.android.home.SidebarToggleButton(leadingAction.action)
                app.lody.android.home.ChatLeadingAction.Back -> LodyRoundGlassButton(LodyIcons.Back, stringResource(R.string.chat_back), visualSize = LodySize.controlMd, fillAlpha = LodyOpacity.glassControlFill, onClick = onBack)
                app.lody.android.home.ChatLeadingAction.None -> Spacer(Modifier.width(LodySpacing.sm))
            }
            val headerTitleAlpha by androidx.compose.animation.core.animateFloatAsState(
                targetValue = if (expanded) 0f else 1f,
                animationSpec = tween(LodyMotion.menuEnterMillis),
                label = "chat-header-title-alpha",
            )
            if (bot != null) {
                app.lody.android.home.BotAvatar(
                    avatarDataUrl = bot.avatarDataUrl,
                    size = 28.dp,
                    active = machineOnline == true,
                    modifier = Modifier.alpha(headerTitleAlpha),
                )
            }
            Column(Modifier.weight(1f).padding(end = BackButtonVisualInset).alpha(headerTitleAlpha)) {
                if (bot != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                    ) {
                        Box(Modifier.weight(1f, fill = false)) {
                            key(currentId) { ConversationTitle(bot.name.ifBlank { title }) }
                        }
                        if (!bot.isOwner && !bot.ownerName.isNullOrBlank()) {
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(LodyRadius.full))
                                    .background(colors.fillSecondary)
                                    .padding(horizontal = LodySpacing.sm, vertical = 2.dp),
                            ) {
                                Text(
                                    stringResource(R.string.bot_header_owner_by, bot.ownerName),
                                    style = LodyTheme.typography.caption,
                                    color = colors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                } else {
                    key(currentId) { ConversationTitle(title) }
                }
                if (bot == null && hostBot != null) {
                    val backLabel = stringResource(R.string.bot_header_back_to_bot, hostBot.name)
                    val hostTargetId = hostBot.sessionId?.takeIf { it.isNotBlank() }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(LodyRadius.full))
                                .background(colors.fillSecondary)
                                .then(
                                    if (hostTargetId != null && onOpenHostedSession != null) {
                                        Modifier
                                            .clickable(role = androidx.compose.ui.semantics.Role.Button) {
                                                onOpenHostedSession(hostTargetId)
                                            }
                                            .semantics { contentDescription = backLabel }
                                    } else Modifier,
                                )
                                .padding(horizontal = LodySpacing.xs + 2.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                        ) {
                            app.lody.android.home.BotAvatar(
                                avatarDataUrl = hostBot.avatarDataUrl,
                                size = 14.dp,
                                active = true,
                            )
                            Text(
                                text = hostBot.name,
                                style = LodyTheme.typography.caption,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (machine.isNotBlank()) {
                            Box(Modifier.weight(1f, fill = false)) {
                                MachineItem(machine, machineOnline, loadMachine, cloudInfo, cloudWakeBusy, onWakeCloudMachine)
                            }
                        }
                    }
                } else if (machine.isNotBlank()) {
                    MachineItem(machine, machineOnline, loadMachine, cloudInfo, cloudWakeBusy, onWakeCloudMachine)
                }
            }
            Box {
                Row(horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs), verticalAlignment = Alignment.CenterVertically) {
                    if (bot != null && botHostedSessions.isNotEmpty() && onOpenHostedSession != null) {
                        Box {
                            LodyRoundGlassButton(
                                icon = LodyIcons.Sessions,
                                contentDescription = stringResource(R.string.bot_header_hosted_sessions),
                                visualSize = LodySize.controlMd,
                                fillAlpha = LodyOpacity.glassControlFill,
                                onClick = {
                                    when {
                                        hostedMenuOpen -> hostedMenuOpen = false
                                        pendingMenu == PendingHeaderMenu.HostedSessions -> pendingMenu = null
                                        imeInsets.getBottom(density) > 0 -> {
                                            headerFocus.clearFocus()
                                            keyboard?.hide()
                                            pendingMenu = PendingHeaderMenu.HostedSessions
                                        }
                                        else -> hostedMenuOpen = true
                                    }
                                },
                            )
                            val urgentBucket = botHostedSessions.firstOrNull {
                                it.bucket == app.lody.android.home.HomeBotHostedBucket.NeedsYou ||
                                    it.bucket == app.lody.android.home.HomeBotHostedBucket.Working
                            }?.bucket
                            if (urgentBucket != null) {
                                Box(
                                    Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(end = LodySpacing.xs, bottom = LodySpacing.xs)
                                        .size(LodyIconSize.xs)
                                        .background(colors.bgOverlay, CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    app.lody.android.home.BotHostedBucketDot(urgentBucket)
                                }
                            }
                            DropdownMenu(
                                expanded = hostedMenuOpen,
                                onDismissRequest = { hostedMenuOpen = false },
                                modifier = Modifier.width(MenuWideWidth),
                                topAligned = true,
                                fillAlpha = LodyOpacity.glassMenuFill,
                            ) {
                                Text(
                                    text = "${stringResource(R.string.bot_header_hosted_sessions)} (${botHostedSessions.size})",
                                    style = LodyTheme.typography.caption,
                                    color = colors.textTertiary,
                                    modifier = Modifier.padding(horizontal = LodySpacing.md, vertical = LodySpacing.xs),
                                )
                                HorizontalDivider(color = colors.borderSubtle)
                                botHostedSessions.forEach { hosted ->
                                    val itemTitle = hosted.title.ifBlank { hosted.place }
                                        .ifBlank { stringResource(R.string.home_bot_hosted_untitled) }
                                    DropdownMenuItem(
                                        text = {
                                            Column {
                                                Text(
                                                    text = itemTitle,
                                                    style = LodyTheme.typography.subhead,
                                                    color = colors.textPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                if (hosted.place.isNotBlank() && hosted.place != itemTitle) {
                                                    Text(
                                                        text = hosted.place,
                                                        style = LodyTheme.typography.caption,
                                                        color = colors.textTertiary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                        },
                                        leadingIcon = {
                                            app.lody.android.home.BotHostedBucketDot(hosted.bucket)
                                        },
                                        onClick = {
                                            hostedMenuOpen = false
                                            onOpenHostedSession(hosted.id)
                                        },
                                    )
                                }
                            }
                        }
                    }
                    if (tabs.any { !it.parentSessionId.isNullOrBlank() }) {
                        Box {
                            LodyRoundGlassButton(
                                icon = LodyIcons.Sessions,
                                contentDescription = androidx.compose.ui.res.pluralStringResource(R.plurals.chat_directory_tabs, tabs.size, tabs.size),
                                visualSize = LodySize.controlMd,
                                fillAlpha = LodyOpacity.glassControlFill,
                                onClick = {
                                    when {
                                        expanded -> { expanded = false; restoringId = null }
                                        pendingMenu == PendingHeaderMenu.Tabs -> pendingMenu = null
                                        imeInsets.getBottom(density) > 0 -> {
                                            headerFocus.clearFocus()
                                            keyboard?.hide()
                                            pendingMenu = PendingHeaderMenu.Tabs
                                        }
                                        else -> { history = false; expanded = true }
                                    }
                                },
                            )
                            if (DirectoryTabs.hasBackgroundUnread(tabs, currentId)) {
                                Box(Modifier.align(Alignment.BottomEnd).padding(end = LodySpacing.xs, bottom = LodySpacing.xs).size(LodyIconSize.xs + LodySpacing.xxs)
                                    .background(colors.bgOverlay, CircleShape), contentAlignment = Alignment.Center) { app.lody.android.home.AttentionGlyph(app.lody.android.home.ChatAttention.Unread) }
                            }
                        }
                    }
                    val menuScroll = rememberScrollState()
                    // Each submenu row's top inside the menu content (px), and where the open submenu's
                    // panel starts, so a child panel opens in place of the row that opened it as on iOS.
                    val submenuRowTops = remember(currentId) { mutableMapOf<MorePage, Float>() }
                    var submenuTop by remember(currentId) { mutableStateOf(0.dp) }
                    LaunchedEffect(more) { if (more) menuScroll.scrollTo(0) }
                    fun submenuRow(target: MorePage): Modifier = Modifier.onGloballyPositioned { coordinates ->
                        // Kept in the menu's content space, so scrolling the menu does not move it; the
                        // scroll position is taken out when the row is tapped.
                        submenuRowTops[target] = coordinates.positionInParent().y
                    }
                    fun openSubmenu(target: MorePage) {
                        // iOS opens a child panel where its row is, not at the menu's top: the child's own
                        // header row covers the row that opened it and the rows above stay visible, dimmed.
                        submenuTop = with(density) {
                            ((submenuRowTops[target] ?: 0f) - menuScroll.value).toDp()
                        }
                        submenuPage = target
                        page = target
                    }
                    Box {
                        LodyRoundGlassButton(
                            icon = LodyIcons.More,
                            contentDescription = stringResource(R.string.bar_more),
                            visualSize = LodySize.controlMd,
                            fillAlpha = LodyOpacity.glassControlFill,
                            onClick = {
                                when {
                                    // A second tap while the keyboard leaves cancels the pending open.
                                    pendingMenu == PendingHeaderMenu.More -> pendingMenu = null
                                    imeInsets.getBottom(density) > 0 -> {
                                        headerFocus.clearFocus()
                                        keyboard?.hide()
                                        pendingMenu = PendingHeaderMenu.More
                                    }
                                    else -> { page = MorePage.Main; more = true }
                                }
                            },
                        )
                        DropdownMenu(
                            expanded = more,
                            onDismissRequest = { more = false; page = MorePage.Main },
                            modifier = Modifier.width(MenuWideWidth),
                            scrollState = menuScroll,
                            topAligned = true,
                            fillAlpha = LodyOpacity.glassMenuFill,
                        ) {
                    // iOS dims the parent menu while one of its submenus is presented.
                    val parentAlpha by androidx.compose.animation.core.animateFloatAsState(
                        targetValue = if (page == MorePage.Main) 1f else MenuParentDimAlpha,
                        animationSpec = androidx.compose.animation.core.tween(LodyMotion.slowMillis),
                        label = "more-parent-dim",
                    )
                    Column(Modifier.fillMaxWidth().alpha(parentAlpha)) {
                    // iOS `moreMenuElements` order: workspace changes / files / find / new Tab /
                    // closed Tabs / rename / owner / copy / remote preview / Today / share / status /
                    // archive, with Delete alone in the last section as iOS's inline menu. A submenu
                    // opens as a nested panel covering the same header top, as a native `UIMenu` child does.
                    if (actions.onWorkspaceChanges != null) MoreMenuItem(
                        text = { Text(stringResource(R.string.workspace_changes_title)) },
                        leadingIcon = { LodyMenuIcon(LodyMenuIcons.WorkspaceChanges) },
                        onClick = { more = false; actions.onWorkspaceChanges?.invoke() },
                    )
                    if (onBrowseFiles != null) MoreMenuItem(text = { Text(stringResource(R.string.files_title)) },
                        leadingIcon = { LodyMenuIcon(LodyMenuIcons.Folder) }, onClick = { more = false; onBrowseFiles() })
                    if (actions.onFind != null) MoreMenuItem(
                        text = { Text(stringResource(R.string.session_action_find)) },
                        leadingIcon = { LodyMenuIcon(LodyIcons.Search) },
                        onClick = { more = false; actions.onFind?.invoke() },
                    )
                    if (!creating && busy == null && !actions.archived) {
                        MoreMenuItem(text = { Text(stringResource(R.string.chat_new_tab)) },
                            leadingIcon = { LodyMenuIcon(LodyMenuIcons.Plus) }, onClick = { more = false; onNewTab() })
                    }
                    if (closedTabs.isNotEmpty()) MoreMenuItem(
                        text = { Text(stringResource(R.string.chat_closed_tabs)) },
                        leadingIcon = { LodyMenuIcon(LodyIcons.History) },
                        trailingIcon = { Icon(LodyMenuIcons.ChevronRight, null, modifier = Modifier.size(LodyIconSize.sm), tint = colors.iconSecondary) },
                        onClick = { more = false; history = true; expanded = true },
                    )
                    if (!actions.archived && actions.onRename != null) MoreMenuItem(
                        text = { Text(stringResource(R.string.session_rename_title)) },
                        leadingIcon = { LodyMenuIcon(LodyMenuIcons.Pencil) },
                        onClick = { more = false; actions.onRename?.invoke() },
                    )
                    if (!actions.archived && actions.owners.size > 1 && actions.onChangeOwner != null) MoreMenuItem(
                        text = { Text(stringResource(R.string.session_owner_change)) },
                        leadingIcon = { LodyMenuIcon(LodyMenuIcons.Owner) },
                        trailingIcon = { Icon(LodyMenuIcons.ChevronRight, null, modifier = Modifier.size(LodyIconSize.sm), tint = colors.iconSecondary) },
                        modifier = submenuRow(MorePage.Owner),
                        onClick = { openSubmenu(MorePage.Owner) },
                    )
                    if (actions.copy != null) MoreMenuItem(
                        text = { Text(stringResource(R.string.session_copy_title)) },
                        leadingIcon = { LodyMenuIcon(LodyMenuIcons.Docs) },
                        trailingIcon = { Icon(LodyMenuIcons.ChevronRight, null, modifier = Modifier.size(LodyIconSize.sm), tint = colors.iconSecondary) },
                        modifier = submenuRow(MorePage.Copy),
                        onClick = { openSubmenu(MorePage.Copy) },
                    )
                    if (previews != null) MoreMenuItem(
                        text = { Text(stringResource(R.string.preview_menu_title)) },
                        leadingIcon = { LodyMenuIcon(LodyMenuIcons.PlayRectangle) },
                        trailingIcon = { Icon(LodyMenuIcons.ChevronRight, null, modifier = Modifier.size(LodyIconSize.sm), tint = colors.iconSecondary) },
                        modifier = submenuRow(MorePage.Preview),
                        onClick = { openSubmenu(MorePage.Preview) },
                    )
                    if (onAutomationSettings != null) MoreMenuItem(
                        text = { Text(stringResource(R.string.automation_tweaks_title)) },
                        leadingIcon = { LodyMenuIcon(LodyIcons.Settings) },
                        onClick = { more = false; onAutomationSettings() },
                    )
                    if (onAddToToday != null) MoreMenuItem(text = { Text(stringResource(R.string.today_action_add_to_today)) },
                        leadingIcon = { LodyMenuIcon(LodyMenuIcons.CalendarPlus) }, onClick = { more = false; onAddToToday() })
                    if (actions.onShareConversation != null || onShareImage != null) MoreMenuItem(
                        text = { Text(stringResource(R.string.session_share_title)) },
                        leadingIcon = { LodyMenuIcon(LodyMenuIcons.Share) },
                        trailingIcon = { Icon(LodyMenuIcons.ChevronRight, null, modifier = Modifier.size(LodyIconSize.sm), tint = colors.iconSecondary) },
                        modifier = submenuRow(MorePage.Share),
                        onClick = { openSubmenu(MorePage.Share) },
                    )
                    if (status != null) MoreMenuItem(
                        text = { Text(stringResource(R.string.status_menu_title)) },
                        leadingIcon = { LodyMenuIcon(LodyIcons.StateIdle) },
                        trailingIcon = { Icon(LodyMenuIcons.ChevronRight, null, modifier = Modifier.size(LodyIconSize.sm), tint = colors.iconSecondary) },
                        modifier = submenuRow(MorePage.Status),
                        onClick = { openSubmenu(MorePage.Status) },
                    )
                    if (actions.onArchive != null) MoreMenuItem(
                        text = { Text(stringResource(if (actions.archived) R.string.home_unarchive else R.string.home_archive)) },
                        leadingIcon = {
                            LodyMenuIcon(if (actions.archived) LodyMenuIcons.Unarchive else LodyMenuIcons.Archive)
                        },
                        onClick = { more = false; actions.onArchive?.invoke() },
                    )
                    if (actions.onDelete != null) {
                        HorizontalDivider(color = colors.borderSubtle)
                        MoreMenuItem(
                            text = { Text(stringResource(R.string.session_delete_action), color = colors.dangerDefault) },
                            leadingIcon = { LodyMenuIcon(LodyMenuIcons.Trash, tint = colors.dangerDefault) },
                            onClick = { more = false; actions.onDelete?.invoke() },
                        )
                    }
                    }
                }
                // The panel stays composed through its exit animation after the header collapses it.
                val openPage = if (page != MorePage.Main) page else submenuPage
                if (openPage != MorePage.Main) {
                    // The nested panel opens at the row that was tapped, its own header row covering
                    // that row; the rows above stay visible behind the dimmed parent menu.
                    DropdownMenu(
                        expanded = more && page != MorePage.Main,
                        onDismissRequest = { more = false; page = MorePage.Main },
                        modifier = Modifier.width(MenuWideWidth + MenuSubmenuOverhang),
                        // The panel starts at the tapped row's top instead of the menu's header top.
                        offset = DpOffset(0.dp, submenuTop),
                        topAligned = true,
                        enterScale = MenuSubmenuEnterScale,
                        scaleMillis = LodyMotion.slowMillis,
                        alphaMillis = LodyMotion.slowMillis,
                        fillAlpha = LodyOpacity.glassMenuFill,
                    ) {
                        MoreMenuItem(
                            text = { Text(stringResource(openPage.menuTitle)) },
                            leadingIcon = { LodyMenuIcon(openPage.menuIcon) },
                            trailingIcon = { Icon(LodyMenuIcons.ChevronDown, null, modifier = Modifier.size(LodyIconSize.sm), tint = colors.iconSecondary) },
                            onClick = { page = MorePage.Main },
                        )
                        HorizontalDivider(color = colors.borderSubtle)
                        when (openPage) {
                            MorePage.Status -> {
                                if (status != null) {
                                    if (status.later) MoreMenuItem(
                                        text = { Text(stringResource(R.string.status_later)) },
                                        leadingIcon = { LodyMenuIcon(LodyMenuIcons.Clock) },
                                        onClick = { more = false; page = MorePage.Main; status.onLater() },
                                    )
                                    if (status.settle) MoreMenuItem(
                                        text = { Text(stringResource(R.string.status_action_settle)) },
                                        leadingIcon = { LodyMenuIcon(LodyMenuIcons.CheckCircle) },
                                        onClick = { more = false; page = MorePage.Main; status.onSettle() },
                                    )
                                    if (status.focus) MoreMenuItem(
                                        text = { Text(stringResource(R.string.status_action_focus)) },
                                        leadingIcon = { LodyMenuIcon(LodyMenuIcons.UndoCircle) },
                                        onClick = { more = false; page = MorePage.Main; status.onFocus() },
                                    )
                                }
                            }
                            MorePage.Preview -> {
                                if (previews != null) {
                                    MoreMenuItem(
                                        text = {
                                            Column {
                                                Text(stringResource(R.string.preview_browser))
                                                previews.browserLabel?.let { label ->
                                                    Text(label, style = LodyTheme.typography.footnote, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                }
                                            }
                                        },
                                        enabled = !previews.browserBusy,
                                        rowHeight = 60.dp,
                                        leadingIcon = { LodyMenuIcon(LodyMenuIcons.Compass) },
                                        onClick = { more = false; page = MorePage.Main; previews.onBrowser() },
                                    )
                                    val iosColor = if (previews.iosDimmed) colors.textDisabled else colors.textPrimary
                                    val iosIconColor = if (previews.iosDimmed) colors.textDisabled else colors.iconPrimary
                                    MoreMenuItem(
                                        text = { Text(stringResource(R.string.preview_ios), color = iosColor) },
                                        leadingIcon = { LodyMenuIcon(LodyIcons.Iphone, tint = iosIconColor) },
                                        onClick = { more = false; page = MorePage.Main; previews.onIosSimulator() },
                                    )
                                    MoreMenuItem(
                                        text = { Text(stringResource(R.string.preview_android)) },
                                        leadingIcon = { LodyMenuIcon(LodyIcons.AndroidPhone) },
                                        onClick = { more = false; page = MorePage.Main; previews.onAndroidEmulator() },
                                    )
                                }
                            }
                            MorePage.Owner -> {
                                actions.owners.forEach { owner ->
                                    MoreMenuItem(
                                        text = { Text(owner.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                        leadingIcon = { app.lody.android.home.Avatar(owner.image, owner.name.ifBlank { "?" }, LodySize.avatarSm) },
                                        trailingIcon = { if (owner.current) Icon(LodyMenuIcons.Checkmark, null, modifier = Modifier.size(LodyIconSize.sm), tint = colors.textPrimary) },
                                        enabled = !owner.current && actions.onChangeOwner != null,
                                        onClick = { more = false; page = MorePage.Main; actions.onChangeOwner?.invoke(owner.id) },
                                    )
                                }
                            }
                            MorePage.Copy -> {
                                val copy = actions.copy
                                if (copy != null) {
                                    copy.onBaseBranch?.let { onBaseBranch ->
                                        MoreMenuItem(
                                            text = {
                                                Column {
                                                    Text(stringResource(R.string.session_copy_base_branch))
                                                    copy.baseBranch?.let { base ->
                                                        Text(base, style = LodyTheme.typography.footnote, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                    }
                                                }
                                            },
                                            leadingIcon = { LodyMenuIcon(LodyMenuIcons.Branch) },
                                            rowHeight = 60.dp,
                                            onClick = { more = false; page = MorePage.Main; onBaseBranch() },
                                        )
                                    }
                                    MoreMenuItem(
                                        text = { Text(stringResource(R.string.session_copy_path)) },
                                        leadingIcon = { LodyMenuIcon(LodyMenuIcons.Folder) },
                                        onClick = { more = false; page = MorePage.Main; copy.onPath() },
                                    )
                                    MoreMenuItem(
                                        text = { Text(stringResource(R.string.session_copy_markdown)) },
                                        leadingIcon = { LodyMenuIcon(LodyMenuIcons.FileText) },
                                        onClick = { more = false; page = MorePage.Main; copy.onMarkdown() },
                                    )
                                    MoreMenuItem(
                                        text = { Text(stringResource(R.string.session_copy_url)) },
                                        leadingIcon = { LodyMenuIcon(LodyMenuIcons.Link) },
                                        onClick = { more = false; page = MorePage.Main; copy.onUrl() },
                                    )
                                    MoreMenuItem(
                                        text = { Text(stringResource(R.string.session_copy_deeplink)) },
                                        leadingIcon = { LodyMenuIcon(LodyMenuIcons.Link) },
                                        onClick = { more = false; page = MorePage.Main; copy.onDeeplink() },
                                    )
                                }
                            }
                            MorePage.Share -> {
                                actions.onShareConversation?.let { share ->
                                    MoreMenuItem(
                                        text = { Text(stringResource(R.string.session_share_conversation)) },
                                        leadingIcon = { LodyMenuIcon(LodyMenuIcons.Link) },
                                        onClick = { more = false; page = MorePage.Main; share() },
                                    )
                                }
                                if (onShareImage != null) {
                                    MoreMenuItem(
                                        text = { Text(stringResource(R.string.share_image_action)) },
                                        enabled = !shareBusy,
                                        leadingIcon = { LodyMenuIcon(LodyMenuIcons.Photo, tint = if (shareBusy) colors.textDisabled else colors.textPrimary) },
                                        onClick = { more = false; page = MorePage.Main; onShareImage() },
                                    )
                                }
                            }
                            MorePage.Main -> {}
                        }
                    }
                }
            }
            }
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false; restoringId = null },
                modifier = Modifier.width(tabsPanelWidth).heightIn(max = 420.dp),
                offset = DpOffset(LodySpacing.xs, 0.dp),
                shape = RoundedCornerShape(ChatTabsPanelCornerRadius),
                topAligned = true,
                contentPadding = PaddingValues(vertical = LodySpacing.xs),
                fillAlpha = LodyOpacity.glassMenuFill,
            ) {
                ChatTabsMenu(
                    tabs = tabs,
                    closed = closedTabs,
                    currentId = currentId,
                    creating = creating,
                    busy = busy,
                    onSelect = { expanded = false; restoringId = null; if (it != currentId) onSelectTab(it) },
                    onNew = { expanded = false; restoringId = null; onNewTab() },
                    onClose = { onChangeTab(it, true) },
                    onRestore = { restoringId = it; onChangeTab(it, false) },
                    initialHistory = history,
                    showNew = false,
                    panelWidth = tabsPanelWidth,
                )
            }
        }
    }
    }
}

/** Horizontally scrollable single-line title with edge fades; full title stays in accessibility semantics. */
@Composable
internal fun ConversationTitle(title: String, modifier: Modifier = Modifier) {
    LodyScrollingFadingText(
        text = title,
        style = LodyTheme.typography.bodyEmphasis,
        color = LodyTheme.colors.textPrimary,
        modifier = modifier.fillMaxWidth(),
    )
}

private fun queueRowsForChat(queued: List<QueuedMessage>, pending: List<Outgoing>): List<ChatQueueRowItem> {
    val pendingQueue = pending.filter { it.delivery == Delivery.Queued }
    val visibleQueued = queued.filterNot { item ->
        pending.any { local ->
            (local.delivery == Delivery.Unknown || local.delivery == Delivery.Failed || local.queueSourceId != null ||
                (local.delivery == Delivery.Queued && local.revision != null)) &&
                item.matchesQueueVersion(local.revision.orEmpty(), local.queueSourceId ?: local.turnId)
        }
    }
    return visibleQueued.map { item ->
        ChatQueueRowItem(
            cid = item.cid,
            id = item.id,
            text = item.task,
            displayText = item.displayText,
            attachments = item.attachments.map { it.displayName },
            paused = item.paused,
            isEditing = item.isEditing,
            steering = item.steering,
            canSteer = item.canSteer,
            isPendingLocal = false,
            source = item,
        )
    } + pendingQueue.filterNot { draft ->
        visibleQueued.any { it.matchesQueueVersion(draft.revision.orEmpty(), draft.turnId) }
    }.map { draft ->
        ChatQueueRowItem(
            cid = "pending:${draft.turnId}",
            id = draft.turnId,
            text = draft.text,
            displayText = draft.shown?.first ?: draft.text,
            attachments = draft.attachments.map { it.name },
            paused = false,
            isEditing = false,
            canSteer = false,
            isPendingLocal = true,
            source = null,
        )
    }
}

@Composable
private fun rememberPendingMessages(
    outbox: SessionOutbox,
    scope: RuntimeScope,
    id: String,
    outboxRecords: List<SessionOutbox.Record>,
    outgoing: List<Outgoing>,
    nonQueuedMessageIds: Set<String>,
    queuedTurnIds: Set<String>,
    inputLandings: SessionInputLandings,
    forgotten: Set<String>,
    live: Boolean,
    showRecent: Boolean,
): List<Outgoing> {
    val offline = remember(outboxRecords, scope, id, showRecent, nonQueuedMessageIds, queuedTurnIds) {
        if (showRecent) outbox.recentInputs(scope, id).filterNot {
            it.turnId in nonQueuedMessageIds || it.turnId in queuedTurnIds
        } else emptyList()
    }
    return remember(outboxRecords, outgoing, nonQueuedMessageIds, queuedTurnIds, inputLandings, forgotten, live, offline) {
        val local = (offline + outboxRecords).filterNot { it.turnId in forgotten }.associateBy { it.turnId }
        val echoes = local.values.map {
            Outgoing(
                it.turnId, it.text, it.at, it.delivery(live), it.previews,
                it.shownText to it.shownReferences, it.quotes, guideDelivery = it.localGuideDelivery,
                revision = it.inputRevision, queueSourceId = it.source?.id ?: it.edit?.inputId,
            )
        }
        (echoes + outgoing.filterNot { it.turnId in local }).filter { item ->
            val record = local[item.turnId]
            if (record != null && (record.versioned || record.pendingOffer)) inputLandings.match(record) == null
            else if (item.delivery == Delivery.Unknown || item.delivery == Delivery.Failed) {
                item.turnId !in nonQueuedMessageIds
            } else {
                item.turnId !in nonQueuedMessageIds && item.turnId !in queuedTurnIds
            }
        }
    }
}

private data class Outgoing(
    val turnId: String, val text: String, val at: String, val delivery: Delivery, val attachments: List<MessageAttachment> = emptyList(),
    /** Text and chip ranges as the sending composer showed them, when it recorded them. */
    val shown: Pair<String, List<app.lody.android.runtime.MessageReference>>? = null,
    /** The turn's quote cards, shown after its text as the runtime appends them. */
    val quotes: List<MessageQuoteCard> = emptyList(),
    val guideDelivery: String? = null,
    val revision: String? = null,
    val queueSourceId: String? = null,
)

/** The quote comment sheet's subject: a new passage ([cardId] null) or a card being edited. */
private data class QuoteEditing(val cardId: String?, val snapshot: String, val comment: String)

internal fun delivery(status: String, delivered: Boolean = false) = when {
    delivered && status !in setOf("queued", "not_sent", "delivery_unknown", "sending") -> Delivery.Seen
    else -> when (status) {
        // Execution failure/cancellation still acknowledges receipt, as on desktop.
        // Only a send failure means the turn was not delivered.
        "seen", "processing", "handled", "failed", "canceled", "completed", "done" -> Delivery.Seen
        "queued" -> Delivery.Queued
        "not_sent" -> Delivery.Failed
        "delivery_unknown" -> Delivery.Unknown
        "sending" -> Delivery.Sending
        else -> Delivery.Sent
    }
}

/** Resolve once at display time so member refreshes do not rebuild Markdown. */
internal fun senderIdentity(userId: String?, me: Account?, member: app.lody.android.auth.WorkspaceMember?, fallback: String, time: String): TurnIdentity {
    if (member != null && member.id == (userId ?: me?.id)) return TurnIdentity(member.name.ifBlank { fallback }, member.image, time)
    if (me != null && (userId == null || userId == me.id)) return TurnIdentity(me.name, me.image, time)
    return TurnIdentity(fallback, time = time)
}

/** The session's assistant, by its last model or its agent type ("claude-code" → "Claude Code"). */
/** The synced Agent Config's name first; a custom command's `custom-<id>` agent type is internal and never shown. */
private fun agentLabel(session: CatalogSession?, configName: String?, custom: String): String =
    configName ?: (if (session?.cliType == "custom") custom else null)
        ?: session?.agentType?.split('-', '_')?.joinToString(" ") { part -> part.replaceFirstChar { it.uppercase() } }
        ?: session?.modelName ?: "Agent"

/** "Worked for 8s" / "1m 05s" once the turn finished; [format] holds one `%1$s`. */
private fun worked(
    message: SessionMessage,
    format: String,
    secondsFormat: String,
    minutesFormat: String,
    hoursFormat: String,
    startOverrideMs: Long? = null,
): String {
    val seconds = messageWorkSeconds(message, startOverrideMs = startOverrideMs) ?: return ""
    val span = formatWorkDuration(seconds, secondsFormat, minutesFormat, hoursFormat)
    return String.format(format, span)
}

/** Today: "09:31"; otherwise "7/9 09:31", in the device's zone. */
private fun turnTime(timestamp: String?): String {
    val instant = timestamp?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return ""
    val zoned = instant.atZone(ZoneId.systemDefault())
    val pattern = if (zoned.toLocalDate() == LocalDate.now()) "HH:mm" else "M/d HH:mm"
    return zoned.format(DateTimeFormatter.ofPattern(pattern))
}

/**
 * Tracks soft-keyboard transitions while [ChatComposer] is focused so collapsing to one line and
 * moving the provider mark start on frame 0 of the keyboard hide animation (`imeAnimationTarget`
 * dropping to 0) instead of waiting for `isImeVisible` to clear on `onEnd`, matching iOS.
 */
internal data class ComposerImeDismissState(
    val sawImeTarget: Boolean = false,
    val sawFloatingIme: Boolean = false,
    val dismissing: Boolean = false,
) {
    fun step(
        focused: Boolean,
        imeTargetVisible: Boolean,
        imeInsetVisible: Boolean,
        imeVisible: Boolean,
    ): ComposerImeDismissState {
        if (!focused) return ComposerImeDismissState()
        if (dismissing) return this
        val nextSawTarget = sawImeTarget || imeTargetVisible
        // Floating keyboards report `isImeVisible = true` with zero bottom inset; do not latch
        // while a docked keyboard is already animating closed (`imeInsetVisible && !imeTargetVisible`).
        val nextSawFloating = sawFloatingIme || (imeVisible && !imeTargetVisible && !imeInsetVisible)
        val shouldDismiss = (nextSawTarget && !imeTargetVisible) || (nextSawFloating && !imeVisible)
        return ComposerImeDismissState(
            sawImeTarget = nextSawTarget,
            sawFloatingIme = nextSawFloating,
            dismissing = shouldDismiss,
        )
    }
}

/**
 * Web's mobile session composer. At rest one capsule line — +, the prompt, the agent's mark ⌄
 * (it opens the run-config sheet) and Send. Editing (or attachments waiting to go) opens it into
 * the new-chat card (`create/CreateSessionScreen` `Composer`): the prompt, then +, the run-config
 * chip (the Role's emoji or the provider's mark, model · effort, the mode's glyph, Plan and Fast
 * when on) and Send. Send becomes Stop while a turn runs and nothing is typed. The one text field
 * stays put across both, so focus and the keyboard survive. No @ button, as web and iOS.
 */
@OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)
@Composable
internal fun ChatComposer(
    prompt: androidx.compose.ui.text.input.TextFieldValue,
    onPromptChange: (androidx.compose.ui.text.input.TextFieldValue) -> Unit,
    onFocusChange: (Boolean) -> Unit,
    focusRequester: androidx.compose.ui.focus.FocusRequester = remember { androidx.compose.ui.focus.FocusRequester() },
    referencePresentation: androidx.compose.ui.text.input.VisualTransformation = androidx.compose.ui.text.input.VisualTransformation.None,
    enabled: Boolean,
    agentCliType: String?,
    agentType: String?,
    roleEmoji: String?,
    roleName: String?,
    agentName: String?,
    face: List<String>,
    mode: String?,
    modeLabel: String?,
    plan: Boolean,
    fast: Boolean,
    onRunConfig: (() -> Unit)?,
    onRevertSwitch: (() -> Unit)? = null,
    stoppable: Boolean,
    stopping: Boolean,
    attachments: List<PendingAttachment>,
    onPickPhotos: () -> Unit,
    onPickFiles: () -> Unit,
    mcp: ComposerMcpState? = null,
    onToggleMcpServer: ((String) -> Unit)? = null,
    onRemoveAttachment: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    /** Quote cards waiting with the attachments; a tap reopens the comment sheet. */
    quotes: List<MessageQuoteCard> = emptyList(),
    onOpenQuote: (MessageQuoteCard) -> Unit = {},
    onRemoveQuote: (String) -> Unit = {},
    usage: app.lody.android.runtime.SessionUsage? = null,
    usageProvider: (() -> app.lody.android.runtime.SessionUsage?)? = null,
    sending: Boolean = false,
    queueEdit: QueueEditState? = null,
    queueDeleteEnabled: Boolean = false,
    onDeleteQueueEdit: (QueueEditState) -> Unit = {},
    onCancelQueueEdit: () -> Unit = {},
    onRemoveKeptAttachment: (String) -> Unit = {},
    onSaveQueueEdit: () -> Unit = {},
    promptSuggestion: app.lody.android.runtime.PromptSuggestionText? = null,
    onApplyPromptSuggestion: (app.lody.android.runtime.PromptSuggestionText) -> Unit = {},
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val isQueueEditing = queueEdit != null
    val active = enabled && !sending && queueEdit?.saving != true
    // Web: "Work with <assistant>" — the Agent Role when one is, else the conversation's agent.
    val workWith = roleName ?: agentName
    val placeholder = when {
        !enabled -> stringResource(R.string.chat_composer_unavailable)
        workWith.isNullOrEmpty() -> stringResource(R.string.chat_composer_placeholder)
        else -> stringResource(R.string.create_composer_placeholder_agent, workWith)
    }
    var focused by remember { mutableStateOf(false) }
    // Dismissing the keyboard (Back, predictive back commit, hide arrow) ends editing on frame 0
    // of the IME hide animation (`imeAnimationTarget` -> 0), so the composer shrinks and moves the
    // provider mark together with the keyboard instead of waiting for `isImeVisible` on `onEnd`.
    val focusManager = LocalFocusManager.current
    val density = LocalDensity.current
    @OptIn(ExperimentalLayoutApi::class)
    val imeVisible = WindowInsets.isImeVisible
    @OptIn(ExperimentalLayoutApi::class)
    val imeTargetInsets = WindowInsets.imeAnimationTarget
    val imeInsets = WindowInsets.ime
    val imeTargetVisible by remember(imeTargetInsets, density) {
        derivedStateOf { imeTargetInsets.getBottom(density) > 0 }
    }
    val imeInsetVisible by remember(imeInsets, density) {
        derivedStateOf { imeInsets.getBottom(density) > 0 }
    }
    var prevImeDismiss by remember { mutableStateOf(ComposerImeDismissState()) }
    val imeDismiss = prevImeDismiss.step(
        focused = focused,
        imeTargetVisible = imeTargetVisible,
        imeInsetVisible = imeInsetVisible,
        imeVisible = imeVisible,
    )
    SideEffect {
        if (prevImeDismiss != imeDismiss) prevImeDismiss = imeDismiss
    }
    LaunchedEffect(imeDismiss.dismissing) {
        if (imeDismiss.dismissing) focusManager.clearFocus()
    }
    val editing = focused && !imeDismiss.dismissing
    val expanded = editing || attachments.isNotEmpty() || quotes.isNotEmpty() || isQueueEditing
    // A capsule at rest, the card while open; shares the composer's single critically-damped spring.
    val radius by androidx.compose.animation.core.animateDpAsState(
        if (expanded) LodyRadius.xl else LodySize.controlLg / 2 + LodySpacing.xs,
        animationSpec = androidx.compose.animation.core.spring(
            dampingRatio = 1f,
            stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow,
        ),
        label = "composer-radius",
    )
    val shape = RoundedCornerShape(radius)
    val runConfigLabel = stringResource(R.string.chat_run_config)
    val showStop = !isQueueEditing && stoppable && prompt.text.isBlank() && attachments.isEmpty() && quotes.isEmpty()
    val hasContent = prompt.text.isNotBlank() || attachments.isNotEmpty() || quotes.isNotEmpty() || (queueEdit?.keptAttachments?.isNotEmpty() == true)
    // A quote card or retained attachment alone is a message.
    val ready = when {
        isQueueEditing -> active && hasContent
        showStop -> !stopping
        else -> active && hasContent
    }

    var showWarning by remember(agentName, onRevertSwitch != null) { mutableStateOf(false) }
    if (showWarning && onRevertSwitch != null) {
        LodyGlassFormSheet(
            title = stringResource(R.string.session_switch_title, agentName.orEmpty()),
            closeLabel = stringResource(R.string.message_close),
            onDismiss = { showWarning = false },
        ) {
            Text(stringResource(R.string.session_switch_message), Modifier.padding(16.dp), color = colors.textPrimary)
            TextButton(onClick = onRevertSwitch) { Text(stringResource(R.string.session_switch_revert)) }
        }
    }

    @Composable
    fun SwitchWarning() {
        if (onRevertSwitch != null) {
            IconButton(onClick = { showWarning = true }) {
                Icon(LodyIcons.Alert, stringResource(R.string.session_switch_warning), tint = Color(0xFFFFC107))
            }
        }
    }

    var attachMenu by remember { mutableStateOf(false) }
    LaunchedEffect(expanded) {
        attachMenu = false
    }

    @Composable
    fun Plus(menuActive: Boolean) {
        Box {
            val attach = stringResource(R.string.create_attach)
            IconButton(onClick = { attachMenu = true }, enabled = active, modifier = Modifier.semantics { contentDescription = attach }.widthIn(min = LodySize.controlMd)) {
                Icon(LodyIcons.Plus, contentDescription = null, tint = colors.iconPrimary, modifier = Modifier.size(LodyIconSize.md))
            }
            ComposerAddMenu(
                expanded = attachMenu && menuActive,
                onDismiss = { attachMenu = false },
                onPickPhotos = onPickPhotos,
                onPickFiles = onPickFiles,
                mcp = mcp,
                onToggleMcpServer = onToggleMcpServer,
            )
        }
    }

    // Stop takes Send's place while a turn runs and nothing is typed (web); Save takes its place while editing a queued message.
    @Composable
    fun Send() {
        val label = stringResource(
            when {
                isQueueEditing -> R.string.chat_queue_save_edit
                showStop -> R.string.chat_stop
                else -> R.string.create_send
            },
        )
        val fill by androidx.compose.animation.animateColorAsState(
            when { showStop -> colors.textPrimary; ready -> colors.accentSolid; else -> colors.fillSecondary }, label = "send-fill",
        )
        LodyFilledIconButton(
            onClick = when {
                isQueueEditing -> onSaveQueueEdit
                showStop -> onStop
                else -> onSend
            },
            enabled = ready,
            modifier = Modifier.padding(LodySpacing.xxs).size(LodySize.controlSm)
                .semantics { contentDescription = label },
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = fill, disabledContainerColor = fill,
                contentColor = if (showStop) colors.bgBase else colors.textOnAccent,
                disabledContentColor = colors.iconTertiary,
            ),
        ) {
            when {
                isQueueEditing && queueEdit?.saving == true -> CircularProgressIndicator(
                    modifier = Modifier.size(LodyIconSize.xs),
                    strokeWidth = 2.dp,
                    color = colors.textOnAccent,
                )
                isQueueEditing -> Icon(
                    LodyIcons.Check,
                    contentDescription = null,
                    tint = if (ready) colors.textOnAccent else colors.iconTertiary,
                    modifier = Modifier.size(LodyIconSize.sm),
                )
                else -> androidx.compose.animation.Crossfade(showStop, label = "send-stop") { stop ->
                    if (stop) Icon(LodyIcons.StopFilled, contentDescription = null, tint = colors.bgBase, modifier = Modifier.size(LodyIconSize.sm))
                    else Icon(LodyIcons.Send, contentDescription = null, tint = if (ready) colors.textOnAccent else colors.iconTertiary, modifier = Modifier.size(LodyIconSize.sm))
                }
            }
        }
    }

    val surfaceAlpha by androidx.compose.animation.core.animateFloatAsState(
        if (expanded) LodyOpacity.floatingSurfaceExpanded else LodyOpacity.floatingSurface,
        animationSpec = androidx.compose.animation.core.spring(
            dampingRatio = 1f,
            stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow,
        ),
        label = "composer-surface-alpha",
    )
    androidx.compose.animation.SharedTransitionLayout {
        Column(
            Modifier
                .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.sm)
                .fillMaxWidth()
                .lodyFloatingSurface(
                    shape = shape,
                    elevation = LodyElevations.md,
                    outline = true,
                    surfaceAlpha = surfaceAlpha,
                )
                .dismissOnPreImeBack(enabled = attachMenu) { attachMenu = false }
                .pointerInput(Unit) {}
                .animateContentSize(androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow))
                .padding(LodySpacing.xs),
        ) {
            if (queueEdit != null) {
                QueueEditBanner(
                    edit = queueEdit,
                    deleteEnabled = queueDeleteEnabled,
                    onDelete = onDeleteQueueEdit,
                    onCancel = onCancelQueueEdit,
                    onRemoveKept = onRemoveKeptAttachment,
                )
            }
            // Picked attachments (thumbnail / file tiles) and quote cards above the prompt (web / iOS attachment stack).
            androidx.compose.animation.AnimatedVisibility(
                attachments.isNotEmpty() || quotes.isNotEmpty(),
                enter = androidx.compose.animation.expandVertically() + androidx.compose.animation.fadeIn(),
                exit = androidx.compose.animation.shrinkVertically() + androidx.compose.animation.fadeOut(),
            ) {
                ComposerAttachmentStrip(
                    attachments = attachments,
                    onRemoveAttachment = onRemoveAttachment,
                    removeEnabled = active,
                    contentPadding = PaddingValues(horizontal = LodySpacing.sm, vertical = LodySpacing.xs),
                    quotes = quotes,
                    onOpenQuote = onOpenQuote,
                    onRemoveQuote = onRemoveQuote,
                )
            }
            // At rest the line holds +, the prompt, the agent's mark ⌄ and Send; open, only the prompt.
            Row(Modifier.fillMaxWidth().heightIn(min = LodySize.controlLg - LodySpacing.xs * 2), verticalAlignment = Alignment.CenterVertically) {
                if (!expanded) Plus(menuActive = !expanded)
                val visibleSuggestion = promptSuggestion?.takeIf {
                    active && !isQueueEditing && prompt.text.isEmpty() && prompt.composition == null
                }
                val showCollapsedPreview = !expanded && prompt.text.isNotEmpty()
                val fieldScrollState = rememberScrollState()
                LaunchedEffect(expanded) {
                    if (!expanded && fieldScrollState.value != 0) {
                        fieldScrollState.scrollTo(0)
                    }
                }
                var fieldLayout by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
                var previewLayout by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
                val bodyLineHeight = with(density) {
                    if (type.body.lineHeight.isSp) type.body.lineHeight.toDp() else 22.dp
                }
                val collapsedLineHeight = with(density) {
                    val activeLayout = if (showCollapsedPreview) previewLayout ?: fieldLayout else fieldLayout
                    val measuredPx = activeLayout
                        ?.takeIf { it.lineCount > 0 }
                        ?.let { maxOf(it.getLineBottom(0), if (it.lineCount == 1) it.size.height.toFloat() else 0f) }
                    if (measuredPx != null && measuredPx > 0f) {
                        maxOf(bodyLineHeight, kotlin.math.ceil(measuredPx).toInt().toDp())
                    } else {
                        bodyLineHeight
                    }
                }
                val maxFieldHeight = if (expanded) bodyLineHeight * 10 else collapsedLineHeight
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = LodySpacing.sm)
                        .heightIn(max = maxFieldHeight)
                        .verticalScroll(fieldScrollState, enabled = expanded),
                ) {
                    val decoration: @Composable (@Composable () -> Unit) -> Unit = { inner ->
                        Box {
                            if (visibleSuggestion != null) {
                                inner()
                                val applyLabel = stringResource(R.string.chat_composer_prompt_suggestion_apply)
                                val applyDesc = stringResource(R.string.chat_composer_prompt_suggestion_apply_desc)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = if (editing) LodySpacing.xs else 0.dp)
                                        .testTag("composer-prompt-suggestion"),
                                    verticalAlignment = Alignment.Top,
                                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .height(LodySize.chipSm)
                                            .clip(RoundedCornerShape(LodyRadius.full))
                                            .background(colors.fillSecondary)
                                            .clickable(role = Role.Button) { onApplyPromptSuggestion(visibleSuggestion) }
                                            .semantics { contentDescription = applyDesc }
                                            .padding(horizontal = LodySpacing.sm)
                                            .testTag("composer-prompt-suggestion-apply"),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = applyLabel,
                                            style = type.caption,
                                            color = colors.textPrimary,
                                            maxLines = 1,
                                        )
                                    }
                                    Text(
                                        text = visibleSuggestion.value,
                                        style = type.body,
                                        color = colors.textSecondary,
                                        maxLines = if (expanded) 3 else 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("composer-prompt-suggestion-text"),
                                    )
                                }
                            } else {
                                if (prompt.text.isEmpty()) Text(placeholder, style = type.body, color = colors.textPlaceholder, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Box(
                                    Modifier
                                        .alpha(if (showCollapsedPreview) 0f else 1f)
                                        .then(if (showCollapsedPreview) Modifier else Modifier.drawInlineTextPills { fieldLayout }),
                                ) {
                                    inner()
                                }
                                if (showCollapsedPreview) {
                                    val preview = remember(prompt.text, referencePresentation) {
                                        collapsedComposerPreview(referencePresentation.filter(AnnotatedString(prompt.text)).text)
                                    }
                                    Text(
                                        text = preview,
                                        style = type.body,
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        onTextLayout = { previewLayout = it },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .drawInlineTextPills { previewLayout }
                                            .clearAndSetSemantics { semanticsTestTag = "composer-collapsed-preview" },
                                    )
                                }
                            }
                        }
                    }
                    // Home moves the conversation between compact and split hosts. Compose
                    // updates a focused field's magnifier while its node is detached on a move.
                    // Remount just the editor, keeping its TextFieldValue and scroll state above.
                    key(app.lody.android.home.LocalLodyWindowMetrics.current.layout.isRegular) {
                        val restoreFocus = remember { focused }
                        LaunchedEffect(Unit) {
                            if (restoreFocus && active) focusRequester.requestFocus()
                        }
                        BasicTextField(
                            value = prompt,
                            visualTransformation = referencePresentation,
                            onValueChange = onPromptChange,
                            onTextLayout = { fieldLayout = it },
                            enabled = active,
                            textStyle = type.body.copy(color = colors.textPrimary),
                            cursorBrush = SolidColor(colors.accentDefault),
                            minLines = if (editing) 3 else 1,
                            maxLines = Int.MAX_VALUE,
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester)
                                .onFocusChanged { focused = it.isFocused; onFocusChange(it.isFocused) }
                                .padding(horizontal = LodySpacing.sm)
                                .semantics { contentDescription = placeholder },
                            decorationBox = decoration,
                        )
                    }
                }
                androidx.compose.animation.AnimatedVisibility(
                    !expanded,
                    enter = androidx.compose.animation.fadeIn(),
                    exit = androidx.compose.animation.fadeOut(),
                ) {
                    val markVisibility = this
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SwitchWarning()
                        // The running agent's mark (the Role's emoji when one is).
                        Row(
                            Modifier
                                .heightIn(min = LodySize.controlMd)
                                .clip(RoundedCornerShape(LodyRadius.md))
                                .clickable(enabled = onRunConfig != null, role = Role.Button) { onRunConfig?.invoke() }
                                .semantics { contentDescription = "$runConfigLabel: ${listOfNotNull(roleName).plus(face).joinToString(", ")}" }
                                .padding(horizontal = LodySpacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                        ) {
                            Box(Modifier.sharedElement(
                                rememberSharedContentState("composer-agent"), markVisibility,
                                boundsTransform = { _, _ -> androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow) },
                            )) {
                                if (roleEmoji != null) Text(roleEmoji, style = type.body)
                                else AgentMark(agentCliType, agentType, colors.iconPrimary, Modifier.size(LodyIconSize.md))
                            }
                        }
                        ScopedSessionUsageButton(usage, usageProvider)
                        Send()
                    }
                }
            }
            androidx.compose.animation.AnimatedVisibility(
                expanded,
                // Let the outer Column's `animateContentSize` own the single height spring so the
                // controls row does not cascade a second spring behind it; `clip = false` keeps
                // the row visible under the shrinking glass clip while it fades out.
                enter = androidx.compose.animation.expandVertically(
                    animationSpec = androidx.compose.animation.core.snap(),
                    expandFrom = Alignment.Top,
                    clip = false,
                ) + fadeIn(
                    androidx.compose.animation.core.spring(
                        dampingRatio = 1f,
                        stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow,
                    ),
                ),
                exit = androidx.compose.animation.shrinkVertically(
                    animationSpec = androidx.compose.animation.core.snap(),
                    shrinkTowards = Alignment.Top,
                    clip = false,
                ) + fadeOut(
                    androidx.compose.animation.core.spring(
                        dampingRatio = 1f,
                        stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow,
                    ),
                ),
            ) {
                val markVisibility = this
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Plus(menuActive = expanded)
                    SwitchWarning()
                    // The run-config chip, as the new-chat page draws it.
                    val fastLabel = stringResource(R.string.run_config_fast)
                    Row(
                        Modifier
                            .weight(1f)
                            .heightIn(min = LodySize.controlMd)
                            .clip(RoundedCornerShape(LodyRadius.md))
                            .clickable(enabled = onRunConfig != null, role = Role.Button) { onRunConfig?.invoke() }
                            .semantics { contentDescription = "$runConfigLabel: ${listOfNotNull(roleName).plus(face).joinToString(", ")}" }
                            .padding(horizontal = LodySpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    ) {
                        // An Agent Role leads with its emoji instead of the assistant's mark (web's Role face).
                        Box(Modifier.sharedElement(
                            rememberSharedContentState("composer-agent"), markVisibility,
                            boundsTransform = { _, _ -> androidx.compose.animation.core.spring(dampingRatio = 1f, stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow) },
                        )) {
                            if (roleEmoji != null) Text(roleEmoji, style = type.subhead)
                            else AgentMark(agentCliType, agentType, colors.iconSecondary, Modifier.size(LodyIconSize.sm))
                        }
                        fun label(named: Boolean) = buildAnnotatedString {
                            // With the Role's name, model · effort recede to secondary ink.
                            if (named) withStyle(SpanStyle(color = colors.textPrimary)) { append(roleName.orEmpty()); append("   ") }
                            face.forEachIndexed { index, part ->
                                if (index > 0) withStyle(SpanStyle(color = colors.textTertiary)) { append("  ·  ") }
                                withStyle(SpanStyle(color = if (named) colors.textSecondary else colors.textPrimary)) { append(part) }
                            }
                        }
                        // The Role's name only when the whole face fits; otherwise the emoji alone marks it.
                        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f, fill = false)) {
                            val measurer = androidx.compose.ui.text.rememberTextMeasurer()
                            val named = label(named = true)
                            val fits = !roleName.isNullOrEmpty() &&
                                measurer.measure(named, type.subhead, maxLines = 1).size.width <= constraints.maxWidth
                            Text(if (fits) named else label(named = false), style = type.subhead, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        app.lody.android.create.ModeMark(mode, modeLabel)
                        if (plan) Icon(LodyIcons.PermissionPlan, contentDescription = stringResource(R.string.run_config_plan), tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
                        if (fast) Text(fastLabel, style = type.caption, color = colors.accentFg)
                    }
                    ScopedSessionUsageButton(usage, usageProvider)
                    Send()
                }
            }
        }
    }
}

/**
 * Folds line breaks (`\r\n`, `\r`, `\n`) into single spaces for the collapsed single-line
 * [ChatComposer] preview while remapping [AnnotatedString.spanStyles] so mention/role highlights
 * stay aligned with the collapsed text.
 */
internal fun collapsedComposerPreview(transformed: AnnotatedString): AnnotatedString {
    val source = transformed.text
    if (source.isEmpty() || (!source.contains('\n') && !source.contains('\r'))) return transformed
    val n = source.length
    val out = StringBuilder(n)
    val offsetMap = IntArray(n + 1)
    var i = 0
    while (i < n) {
        val c = source[i]
        if (c == '\r' || c == '\n') {
            val spaceStart = out.length
            out.append(' ')
            while (i < n && (source[i] == '\r' || source[i] == '\n')) {
                offsetMap[i] = spaceStart
                i++
            }
        } else {
            offsetMap[i] = out.length
            out.append(c)
            i++
        }
    }
    offsetMap[n] = out.length
    return buildAnnotatedString {
        append(out.toString())
        transformed.spanStyles.forEach { span ->
            val start = offsetMap[span.start.coerceIn(0, n)]
            val end = offsetMap[span.end.coerceIn(0, n)]
            if (start < end) {
                addStyle(span.item, start, end)
            }
        }
        transformed.getStringAnnotations(
            app.lody.android.designsystem.LODY_INLINE_PILL_ANNOTATION_TAG,
            0,
            n,
        ).forEach { annotation ->
            val start = offsetMap[annotation.start.coerceIn(0, n)]
            val end = offsetMap[annotation.end.coerceIn(0, n)]
            if (start < end) {
                addStringAnnotation(annotation.tag, annotation.item, start, end)
            }
        }
    }
}

/**
 * Web `SessionInfoBar` above the composer as grouped capsules, so the composer stays the only
 * full-width shape: the computer (menu names it), the context (PR or branch with ±diff; menu
 * opens the PR or copies the branch) and, pinned trailing, the repository action as a neutral
 * split capsule. Colour is for status only, so Send stays the one accent. It never scrolls: the
 * first stage that fits on one line wins — the diff hidden, then the context label narrowed step
 * by step — and the narrowest stage clips the context instead of ever wrapping. iOS:
 * `ChatActionBarView`.
 */
@Composable
internal fun ChatActionBar(
    bar: SessionInfoBar,
    onAction: (SessionInfoBar.Action) -> Unit,
    onCopied: (String) -> Unit,
    writing: SessionInfoBar.Action? = null,
    /** Space below a shown bar before the queue; iOS `ChatComposerView.queueGap`. */
    queueGap: Dp = 0.dp,
    /** A merge or Ready for review on the bar's PR is in flight: a spinner replaces its mark. */
    pullRequestBusy: Boolean = false,
    relations: (@Composable () -> Unit)? = null,
    /** Device preview capsules (iOS Simulator, Android Emulator), leading the bar. */
    devices: (@Composable () -> Unit)? = null,
    /** Opens the action bar's primary PR panel (hosted at ChatScreen level outside FirstThatFits). */
    onOpenPrimaryPullRequest: (() -> Unit)? = null,
    /** Opens a Project group member's PR panel by member id (hosted outside FirstThatFits). */
    onOpenGroupMemberPullRequest: ((String) -> Unit)? = null,
    /** Opens the working tree's changed files for this conversation, for one comparison scope. */
    onOpenWorkspaceChanges: ((DiffScope) -> Unit)? = null,
    /** Reads the uncommitted list for the menu's row and ± counts; null or a failure hides them. */
    loadUncommittedTotals: (suspend () -> UncommittedSummary?)? = null,
    /** Opens one linked PR's panel (another provider opens in the browser). */
    onOpenLink: ((SessionInfoBar.LinkItem) -> Unit)? = null,
    /** Writes the user's unlink record for one linked PR URL. */
    onUnlink: ((String) -> Unit)? = null,
) {
    val context = bar.group != null || bar.links.isNotEmpty() || bar.branch.isNotEmpty() || bar.repository.isNotEmpty()
    val diff = bar.hasDiff
    if (!context && !diff && bar.actions.isEmpty() && relations == null && devices == null) return
    @Composable fun Leading(diffDot: Boolean, labelMax: Dp, modifier: Modifier = Modifier) {
        Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
            devices?.invoke()
            relations?.invoke()
            if (bar.group != null) GroupContextItem(bar, bar.group, diffDot, onCopied, onOpenGroupMemberPullRequest, labelMax)
            else if (context || diff) ContextItem(bar, diffDot, onCopied, onOpenPrimaryPullRequest, busy = pullRequestBusy, labelMax = labelMax,
                onOpenWorkspaceChanges = onOpenWorkspaceChanges, loadUncommittedTotals = loadUncommittedTotals,
                onOpenLink = onOpenLink, onUnlink = onUnlink)
        }
    }
    @Composable fun Action() {
        if (writing != null) ActionSplit(listOf(writing), onAction, pending = true)
        else if (bar.actions.isNotEmpty()) ActionSplit(bar.actions, onAction)
    }
    @Composable fun Line(fill: Boolean, diffDot: Boolean, labelMax: Dp, last: Boolean = false) {
        Row(
            if (fill) Modifier.fillMaxWidth() else Modifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
        ) {
            // The last stage clips the context rather than wrapping or pushing the action off.
            if (last) Leading(diffDot, labelMax, Modifier.weight(1f).clipToBounds())
            else {
                Leading(diffDot, labelMax)
                if (fill) Spacer(Modifier.weight(1f))
            }
            Action()
        }
    }
    // Everything stays on one line: narrow the context label with the diff visible first, then
    // drop the diff and continue narrowing step by step; the last stage clips rather than wraps.
    val stageSpecs = actionBarStages()
    val stages: List<@Composable (Boolean) -> Unit> = stageSpecs.map { spec ->
        @Composable { fill: Boolean -> Line(fill, diffDot = spec.diffDot, spec.labelMax) }
    }
    FirstThatFits(
        Modifier.padding(horizontal = LodyLayout.screenPaddingX).padding(top = LodySpacing.xs).padding(bottom = queueGap).fillMaxWidth(),
        stages = stages,
    ) { Line(fill = true, diffDot = true, stageSpecs.last().labelMax, last = true) }
}

internal data class ActionBarStage(val diffDot: Boolean, val labelMax: Dp)

internal fun actionBarStages(): List<ActionBarStage> {
    val diffCaps = listOf(160.dp, 140.dp, 120.dp, 96.dp)
    val caps = listOf(160.dp, 120.dp, 96.dp, 72.dp, 56.dp, 40.dp)
    return diffCaps.map { ActionBarStage(diffDot = false, labelMax = it) } +
        caps.map { ActionBarStage(diffDot = true, labelMax = it) }
}

/**
 * Shows the first stage whose natural one-line width fits (each is probed unfilled, then shown
 * filled to the available width), else [fallback].
 */
@Composable
private fun FirstThatFits(modifier: Modifier, stages: List<@Composable (fill: Boolean) -> Unit>, fallback: @Composable () -> Unit) {
    SubcomposeLayout(modifier) { constraints ->
        val loose = Constraints(maxHeight = constraints.maxHeight)
        val index = stages.indices.firstOrNull { i ->
            val width = subcompose("probe$i") { stages[i](false) }.maxOfOrNull { it.measure(loose).width } ?: 0
            width <= constraints.maxWidth
        }
        val placeables = subcompose("show${index ?: "fallback"}") {
            if (index != null) stages[index](true) else fallback()
        }.map { it.measure(constraints.copy(minWidth = 0)) }
        layout(constraints.maxWidth, placeables.maxOfOrNull { it.height } ?: 0) { placeables.forEach { it.place(0, 0) } }
    }
}

private val CapsuleHeight = 36.dp

/** One translucent floating capsule of the bar. */
@Composable
private fun Modifier.barCapsule(): Modifier = this
    .height(CapsuleHeight)
    .lodyFloatingCapsule(surfaceAlpha = LodyOpacity.floatingSurface)

/** A tappable cell inside a capsule; the capsule draws the surface. */
@Composable
private fun BarCell(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, onLongClick: (() -> Unit)? = null, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier
            .height(CapsuleHeight)
            .widthIn(min = CapsuleHeight)
            .clip(RoundedCornerShape(percent = 50))
            .combinedClickable(role = Role.Button, onClickLabel = label, onClick = onClick, onLongClick = onLongClick)
            .semantics { contentDescription = label }
            .padding(horizontal = LodySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs, Alignment.CenterHorizontally),
        content = content,
    )
}

internal enum class MachineHeaderTone { Secondary, Warning }

internal data class MachineHeaderPresentation(
    val icon: ImageVector,
    val statusRes: Int,
    val tone: MachineHeaderTone,
    val showOfflineSuffix: Boolean,
)

internal fun machineHeaderPresentation(online: Boolean?): MachineHeaderPresentation = when (online) {
    true -> MachineHeaderPresentation(
        icon = LodyIcons.StateDone,
        statusRes = R.string.machine_online,
        tone = MachineHeaderTone.Secondary,
        showOfflineSuffix = false,
    )
    false -> MachineHeaderPresentation(
        icon = LodyIcons.Alert,
        statusRes = R.string.home_offline,
        tone = MachineHeaderTone.Warning,
        showOfflineSuffix = true,
    )
    null -> MachineHeaderPresentation(
        icon = LodyIcons.Cloud,
        statusRes = R.string.machine_status_unknown,
        tone = MachineHeaderTone.Secondary,
        showOfflineSuffix = false,
    )
}

internal data class MachinePanelData(
    val owner: app.lody.android.auth.WorkspaceMember? = null,
    val shared: Boolean? = null,
    val online: Boolean? = null,
)

@Composable
private fun MachineItem(
    name: String,
    online: Boolean?,
    load: suspend () -> MachinePanelData,
    cloudInfo: CloudMachineDisplayInfo? = null,
    cloudWakeBusy: Boolean = false,
    onWakeCloudMachine: (() -> Unit)? = null,
) {
    val colors = LodyTheme.colors
    val presentation = machineHeaderPresentation(online)
    val cloudStateLabel = cloudInfo?.let { stringResource(CloudMachineFormatting.displayStateShortLabelRes(it.displayState)) }
    val cloudLongLabel = cloudInfo?.let { stringResource(CloudMachineFormatting.displayStateLabelRes(it.displayState)) }
    val isWarning = if (cloudInfo != null) {
        cloudInfo.displayState == CloudMachineDisplayState.ERROR
    } else {
        presentation.tone == MachineHeaderTone.Warning
    }
    val headerIcon = when {
        cloudInfo == null -> presentation.icon
        cloudInfo.displayState == CloudMachineDisplayState.ERROR -> LodyIcons.Alert
        cloudInfo.displayState == CloudMachineDisplayState.ASLEEP || cloudInfo.displayState == CloudMachineDisplayState.STOPPING -> LodyIcons.Moon
        else -> LodyIcons.Cloud
    }
    val iconTint = if (isWarning) colors.warningDefault else colors.iconSecondary
    val textColor = if (isWarning) colors.warningDefault else colors.textSecondary
    val statusLabel = cloudStateLabel ?: stringResource(presentation.statusRes)
    val showStatusSuffix = if (cloudInfo != null) cloudInfo.displayState != CloudMachineDisplayState.AWAKE else presentation.showOfflineSuffix
    var open by remember { mutableStateOf(false) }
    var data by remember(name) { mutableStateOf(MachinePanelData(online = online)) }
    LaunchedEffect(open, name) {
        if (open) {
            data = MachinePanelData(online = online)
            data = load()
        }
    }
    Box {
        Row(
            Modifier
                .testTag("chat-header-machine")
                .clickable { open = true }
                .semantics {
                    contentDescription = "$name, $statusLabel"
                }
                .padding(vertical = LodySpacing.xxs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
        ) {
            Icon(
                headerIcon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(LodyIconSize.xs),
            )
            Text(
                name,
                style = LodyTheme.typography.footnote,
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (showStatusSuffix) {
                Text(
                    "· $statusLabel",
                    style = LodyTheme.typography.footnote,
                    color = textColor,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            Column(Modifier.widthIn(max = LodyLayout.readableMaxWidth).padding(LodySpacing.lg), verticalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                    Icon(if (cloudInfo != null) LodyIcons.Cloud else LodyIcons.Desktop, contentDescription = null, modifier = Modifier.size(LodyIconSize.md))
                    Text(name, style = LodyTheme.typography.bodyEmphasis, modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val panelPresentation = machineHeaderPresentation(data.online)
                    val panelStatus = cloudLongLabel ?: stringResource(panelPresentation.statusRes)
                    val panelWarning = if (cloudInfo != null) cloudInfo.displayState == CloudMachineDisplayState.ERROR else panelPresentation.tone == MachineHeaderTone.Warning
                    Text(
                        panelStatus,
                        style = LodyTheme.typography.footnote,
                        color = if (panelWarning) colors.warningDefault else colors.textSecondary,
                    )
                }
                if (cloudInfo != null) {
                    val specText = stringResource(CloudMachineFormatting.shapeCompactLabelRes(cloudInfo.shape))
                    val regionText = CloudMachineFormatting.regionDisplayLabel(cloudInfo.region)
                    val metaLine = listOfNotNull(
                        stringResource(R.string.cloud_machines_badge_label),
                        specText,
                        regionText,
                    ).joinToString(" · ")
                    Text(metaLine, style = LodyTheme.typography.subhead, color = colors.textSecondary)
                    if (cloudInfo.isWakeable && onWakeCloudMachine != null) {
                        LodyGlassCapsuleButton(
                            text = stringResource(R.string.cloud_machines_compute_wake_action),
                            onClick = onWakeCloudMachine,
                            loading = cloudWakeBusy,
                            enabled = !cloudWakeBusy,
                            modifier = Modifier.testTag("chat-machine-panel-wake"),
                        )
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                        val ownerName = data.owner?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.machine_owner_unknown)
                        app.lody.android.home.Avatar(data.owner?.image, ownerName, LodySize.controlSm)
                        Text(ownerName, style = LodyTheme.typography.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(stringResource(when (data.shared) { true -> R.string.machine_shared; false -> R.string.projects_github_private; null -> R.string.machine_visibility_unknown }), style = LodyTheme.typography.subhead, color = colors.textSecondary)
                }
            }
        }
    }
}

internal fun formatDiffCount(count: Int, locale: Locale = Locale.getDefault()): String =
    NumberFormat.getIntegerInstance(locale).format(count)

@Composable
private fun workspaceDiffLabel(added: Int, removed: Int, files: Int?): String = if (added + removed > 0) {
    "+${formatDiffCount(added)} −${formatDiffCount(removed)}"
} else {
    pluralStringResource(R.plurals.chat_files_count, files ?: 0, files ?: 0)
}

@Composable
private fun workspaceDiffLabel(bar: SessionInfoBar): String = workspaceDiffLabel(bar.added, bar.removed, bar.files)

@Composable
private fun WorkspaceDiffSummary(added: Int, removed: Int, files: Int?, style: androidx.compose.ui.text.TextStyle) {
    val colors = LodyTheme.colors
    if (added + removed > 0) {
        Text("+${formatDiffCount(added)}", style = style, color = colors.diffAddedText, maxLines = 1)
        Text("−${formatDiffCount(removed)}", style = style, color = colors.diffRemovedText, maxLines = 1)
    } else {
        Text(workspaceDiffLabel(added, removed, files), style = style, color = colors.textSecondary, maxLines = 1)
    }
}

/**
 * PR number, else branch, else the repository name without its owner, with the ±diff in the same
 * capsule (a dot when space is short; the counts then lead the menu). CI trouble tints the glyph.
 */
@Composable
private fun ContextItem(
    bar: SessionInfoBar,
    diffDot: Boolean,
    onCopied: (String) -> Unit,
    onOpenPrimaryPullRequest: (() -> Unit)?,
    modifier: Modifier = Modifier,
    busy: Boolean = false,
    labelMax: Dp = 160.dp,
    onOpenWorkspaceChanges: ((DiffScope) -> Unit)? = null,
    loadUncommittedTotals: (suspend () -> UncommittedSummary?)? = null,
    onOpenLink: ((SessionInfoBar.LinkItem) -> Unit)? = null,
    onUnlink: ((String) -> Unit)? = null,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var open by remember { mutableStateOf(false) }
    val pr = bar.pullRequest
    val verdict = ciVerdict(pr?.ci)
    // One PR keeps the View PR row; more, or links GitHub has not confirmed, list every PR (web's
    // linked-PR list). Either way each PR can be opened, copied or unlinked.
    val listed = bar.links.size > 1 || bar.links.any { it.pullRequest == null }
    val lead = bar.links.firstOrNull()
    val label = pr?.let { "#${it.number}" } ?: lead?.let { link -> link.number?.let { "#$it" } ?: "PR" }
        ?: bar.branch.ifEmpty { bar.repository.substringAfterLast('/') }
    val copied = stringResource(R.string.bar_branch_copied)
    val diff = bar.hasDiff
    val counts = workspaceDiffLabel(bar)
    val showsContext = lead != null || bar.branch.isNotEmpty() || bar.repository.isNotEmpty()
    val description = listOfNotNull(bar.repository, bar.branch, label, verdict, counts.takeIf { diff })
        .filter { it.isNotEmpty() }.distinct().joinToString(", ")
    // The catalog carries only the branch totals; the live uncommitted list supplies the menu's
    // Uncommitted row and ±, including before the catalog reports a new change.
    var uncommittedTotals by remember(bar.repository, bar.branch) { mutableStateOf<UncommittedSummary?>(null) }
    // Bumped by openMenu(), so a second click while the menu is already open still refetches.
    var totalsLoad by remember(bar.repository, bar.branch) { mutableIntStateOf(0) }
    LaunchedEffect(open, totalsLoad, bar.repository, bar.branch) {
        if (!open) return@LaunchedEffect
        uncommittedTotals = try {
            loadUncommittedTotals?.invoke()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
    val changeScopes = workspaceDiffScopes(diff, uncommittedTotals?.files ?: 0)
    // Drop the previous open's counts before the menu composes; the effect then loads fresh ones.
    fun openMenu() {
        uncommittedTotals = null
        totalsLoad++
        open = true
    }
    Box(modifier.barCapsule()) {
        // Always choose a destination before opening the PR or inspecting changes.
        BarCell(
            description,
            onClick = { openMenu() },
            Modifier.padding(horizontal = LodySpacing.xs),
            onLongClick = if (pr != null) ({ openMenu() }) else null,
        ) {
            if (showsContext) {
                if (pr != null && busy) CircularProgressIndicator(Modifier.size(LodyIconSize.sm), strokeWidth = 2.dp, color = colors.iconSecondary)
                else if (pr != null) app.lody.android.designsystem.LodyPullRequestIcon(pr.displayStatus, pr.ci)
                else if (lead != null) Icon(LodyIcons.PullRequest, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
                else Icon(LodyIcons.Branch, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
                Text(label, style = type.subhead, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                    // Not weighted: the fitting probe measures unbounded, where a weight would read as zero.
                    modifier = Modifier.widthIn(max = labelMax))
            }
            if (diff && (!diffDot || !showsContext)) {
                val style = type.subhead.copy(fontFeatureSettings = "tnum")
                WorkspaceDiffSummary(bar.added, bar.removed, bar.files, style)
            }
            val optionCount = bar.links.size + changeScopes.size + (if (bar.branch.isNotEmpty()) 1 else 0)
            if (optionCount > 1) {
                Icon(LodyIcons.Expand, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
            }
        }
        DropdownMenu(open, onDismissRequest = { open = false }, modifier = Modifier.width(320.dp)) {
            if (bar.repository.isNotEmpty()) {
                Text(bar.repository, style = type.subhead, color = colors.textSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = LodySpacing.md, vertical = LodySpacing.xs))
            }
            if (bar.branch.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(start = LodySpacing.md), verticalAlignment = Alignment.CenterVertically) {
                    Text(bar.branch, style = type.footnote, color = colors.textSecondary, maxLines = 1,
                        overflow = TextOverflow.MiddleEllipsis, modifier = Modifier.weight(1f))
                    IconButton(onClick = {
                        open = false
                        clipboard.setText(androidx.compose.ui.text.AnnotatedString(bar.branch))
                        onCopied(copied)
                    }) {
                        Icon(LodyIcons.Copy, contentDescription = stringResource(R.string.bar_copy_branch),
                            tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
                    }
                }
            }
            if (pr != null && !listed) {
                MoreMenuItem(
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.bar_view_pr), style = type.body, modifier = Modifier.width(100.dp))
                            Text("#${pr.number}", style = type.body.copy(fontFeatureSettings = "tnum"))
                        }
                    },
                    leadingIcon = { app.lody.android.designsystem.LodyPullRequestIcon(pr.displayStatus, pr.ci, size = LodyIconSize.md) },
                    trailingIcon = lead?.let { link -> { PullRequestLinkMenu(link, "#${pr.number}", onCopied, onUnlink) { open = false } } },
                    onClick = { open = false; onOpenPrimaryPullRequest?.invoke() },
                )
            }
            if (listed) PullRequestLinkList(bar, onCopied, onUnlink) { link ->
                open = false
                if (link.pullRequest != null && link.pullRequest == pr) onOpenPrimaryPullRequest?.invoke() else onOpenLink?.invoke(link)
            }
            changeScopes.forEach { diffScope ->
                val uncommitted = diffScope == DiffScope.Uncommitted
                MoreMenuItem(
                    text = {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                stringResource(if (uncommitted) R.string.bar_workspace_changes_uncommitted else R.string.bar_workspace_changes),
                                style = type.body,
                                modifier = Modifier.weight(1f),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs), verticalAlignment = Alignment.CenterVertically) {
                                if (uncommitted) {
                                    uncommittedTotals?.takeIf { it.files > 0 }?.totals?.let {
                                        WorkspaceDiffSummary(it.added, it.removed, it.files, type.body.copy(fontFeatureSettings = "tnum"))
                                    }
                                } else WorkspaceDiffSummary(bar.added, bar.removed, bar.files, type.body.copy(fontFeatureSettings = "tnum"))
                                Icon(LodyIcons.Forward, contentDescription = null, tint = colors.iconTertiary, modifier = Modifier.size(LodyIconSize.sm))
                            }
                        }
                    },
                    leadingIcon = { Icon(LodyIcons.WorkspaceChanges, contentDescription = null, modifier = Modifier.size(LodyIconSize.md)) },
                    onClick = { open = false; onOpenWorkspaceChanges?.invoke(diffScope) },
                    enabled = onOpenWorkspaceChanges != null,
                )
            }
        }
    }
}

/**
 * Web `SessionPullRequestLinksPanel`, inside the context menu: every PR across repositories, the
 * primary first, then other PRs and links GitHub has not confirmed with their reason. A row opens
 * the PR panel; its trailing menu opens it on GitHub, copies its link or unlinks it.
 */
@Composable
private fun PullRequestLinkList(
    bar: SessionInfoBar,
    onCopied: (String) -> Unit,
    onUnlink: ((String) -> Unit)?,
    onOpen: (SessionInfoBar.LinkItem) -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    Row(Modifier.padding(horizontal = LodySpacing.md, vertical = LodySpacing.xs), horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs)) {
        Text(stringResource(R.string.bar_pr_links_title), style = type.footnote, color = colors.textSecondary)
        Text("${bar.links.size}", style = type.footnote, color = colors.textTertiary)
    }
    val states = mapOf(
        "open" to stringResource(R.string.home_pr_open), "merged" to stringResource(R.string.home_pr_merged),
        "closed" to stringResource(R.string.home_pr_closed), "draft" to stringResource(R.string.home_pr_draft),
        "queued" to stringResource(R.string.home_pr_queued),
    )
    val reasons = mapOf(
        "checking" to stringResource(R.string.bar_pr_links_checking), "unreadable" to stringResource(R.string.bar_pr_links_unreadable),
        "unsupported" to stringResource(R.string.bar_pr_links_unsupported),
    )
    bar.links.forEach { link ->
        val label = pullRequestLinkLabel(link, bar.repository)
        val pr = link.pullRequest
        val subtitle = if (pr != null) listOfNotNull(states[pr.displayStatus], ciVerdict(pr.ci)).joinToString(" · ") else reasons[link.reason].orEmpty()
        MoreMenuItem(
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs)) {
                        Text(label, style = type.body.copy(fontFeatureSettings = "tnum"), maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                            modifier = Modifier.weight(1f, fill = false))
                        if (link.primary) Text(
                            stringResource(R.string.bar_pr_links_primary), style = type.caption, color = colors.textSecondary,
                            modifier = Modifier.background(colors.fillSecondary, RoundedCornerShape(50)).padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                    }
                    if (subtitle.isNotEmpty()) Text(subtitle, style = type.footnote, color = colors.textSecondary, maxLines = if (pr == null) 3 else 1,
                        overflow = TextOverflow.Ellipsis)
                }
            },
            leadingIcon = {
                if (pr != null) app.lody.android.designsystem.LodyPullRequestIcon(pr.displayStatus, pr.ci, size = LodyIconSize.md)
                else Icon(if (link.reason == "checking") LodyIcons.Clock else LodyIcons.Alert, contentDescription = null,
                    tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.md))
            },
            trailingIcon = { PullRequestLinkMenu(link, label, onCopied, onUnlink.takeIf { link.reason != "unsupported" }) {} },
            onClick = { onOpen(link) },
        )
    }
}

/** `#12` in the conversation's repository, `owner/repo#12` elsewhere, the URL when unreadable. */
internal fun pullRequestLinkLabel(link: SessionInfoBar.LinkItem, repository: String): String {
    val number = link.number ?: return link.url
    val repo = link.repository ?: return link.url
    return if (repo.equals(repository, ignoreCase = true)) "#$number" else "$repo#$number"
}

/** One linked PR's actions: open it on GitHub, copy its link, unlink it from the conversation. */
@Composable
private fun PullRequestLinkMenu(
    link: SessionInfoBar.LinkItem,
    label: String,
    onCopied: (String) -> Unit,
    onUnlink: ((String) -> Unit)?,
    onDone: () -> Unit,
) {
    val colors = LodyTheme.colors
    val browser = androidx.compose.ui.platform.LocalUriHandler.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val copied = stringResource(R.string.preview_link_copied)
    var open by remember(link.url) { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(LodyIcons.More, contentDescription = "${stringResource(R.string.chat_queue_more_actions)}: $label",
                tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
        }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            MoreMenuItem(
                text = { Text(stringResource(R.string.bar_open_github)) },
                leadingIcon = { Icon(LodyIcons.ExternalLink, contentDescription = null, modifier = Modifier.size(LodyIconSize.md)) },
                onClick = { open = false; onDone(); runCatching { browser.openUri(link.url) } },
            )
            MoreMenuItem(
                text = { Text(stringResource(R.string.preview_copy_link)) },
                leadingIcon = { Icon(LodyIcons.Link, contentDescription = null, modifier = Modifier.size(LodyIconSize.md)) },
                onClick = {
                    open = false
                    onDone()
                    clipboard.setText(androidx.compose.ui.text.AnnotatedString(link.url))
                    onCopied(copied)
                },
            )
            if (onUnlink != null) MoreMenuItem(
                text = { Text(stringResource(R.string.bar_pr_links_unlink), color = colors.dangerDefault) },
                leadingIcon = { Icon(LodyIcons.Trash, contentDescription = null, tint = colors.dangerDefault, modifier = Modifier.size(LodyIconSize.md)) },
                onClick = { open = false; onDone(); onUnlink(link.url) },
            )
        }
    }
}

/**
 * A Project group's context: the repository and PR counts with the group-wide ±diff; tapping opens
 * a sheet listing every member with its branch, ±diff and current PR (web `SessionProjectMembersChip`,
 * without a hidden selected member). A member's PR opens the PR panel, where Merge acts on that PR.
 * iOS: `GroupMembersPopover`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GroupContextItem(
    bar: SessionInfoBar,
    run: CatalogProjectRun,
    diffDot: Boolean,
    onCopied: (String) -> Unit,
    onOpenGroupMemberPullRequest: ((String) -> Unit)?,
    labelMax: Dp = 160.dp,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val copied = stringResource(R.string.bar_branch_copied)
    var open by remember { mutableStateOf(false) }
    val prs = run.pullRequests
    val repositories = androidx.compose.ui.res.pluralStringResource(R.plurals.bar_group_repositories, run.members.size, run.members.size)
    val prCount = androidx.compose.ui.res.pluralStringResource(R.plurals.bar_group_pull_requests, prs.size, prs.size)
    val label = if (prs.isEmpty()) repositories else "$repositories · $prCount"
    // A failing check anywhere is the one thing worth colour on the capsule.
    val failing = prs.any { (it.status == "open" || it.status == "draft") && (it.ci == "f" || it.ci == "e") }
    val diff = bar.hasDiff
    val description = listOf(run.name, label, if (diff) workspaceDiffLabel(bar) else "").filter { it.isNotEmpty() }.joinToString(", ")
    Box(Modifier.barCapsule()) {
        BarCell(description, onClick = { open = true }, Modifier.padding(horizontal = LodySpacing.xs)) {
            Icon(LodyIcons.ProjectGroup, contentDescription = null,
                tint = if (failing) colors.dangerDefault else colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
            Text(label, style = type.subhead, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = labelMax))
            if (diff && !diffDot) {
                val style = type.subhead.copy(fontFeatureSettings = "tnum")
                WorkspaceDiffSummary(bar.added, bar.removed, bar.files, style)
            }
            Icon(LodyIcons.Expand, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
        }
    }
    if (open) ModalBottomSheet(onDismissRequest = { open = false }, containerColor = colors.bgBase) {
        Column(Modifier.padding(bottom = LodySpacing.xl)) {
            Column(Modifier.padding(horizontal = LodySpacing.lg).padding(bottom = LodySpacing.sm)) {
                Text(run.name, style = type.headline, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val members = androidx.compose.ui.res.pluralStringResource(R.plurals.create_group_members, run.members.size, run.members.size)
                Text(if (prs.isEmpty()) members else "$members · $prCount", style = type.footnote, color = colors.textSecondary)
            }
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(run.members, key = { it.id }) { item ->
                    GroupMemberRow(
                        item,
                        onOpen = { open = false; onOpenGroupMemberPullRequest?.invoke(item.id) },
                        onCopyBranch = { branch ->
                            clipboard.setText(androidx.compose.ui.text.AnnotatedString(branch))
                            onCopied(copied)
                        },
                    )
                }
            }
            if (diff) {
                // Group-wide totals stay display only; a member's own diff opens from its PR.
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    Icon(LodyIcons.WorkspaceChanges, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.md))
                    Text(stringResource(R.string.bar_group_all_changes), style = type.body, color = colors.textPrimary, modifier = Modifier.weight(1f))
                    val style = type.body.copy(fontFeatureSettings = "tnum")
                    WorkspaceDiffSummary(bar.added, bar.removed, bar.files, style)
                }
            }
        }
    }
}

/** One member: identity, path · branch (or the in-place note) and ±diff, then its PR or a copy-branch button. */
@Composable
private fun GroupMemberRow(member: CatalogProjectMember, onOpen: () -> Unit, onCopyBranch: (String) -> Unit) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val pr = member.pullRequest
    val detail = listOfNotNull(
        member.path.takeIf { it != member.identity },
        if (member.inPlace) stringResource(R.string.bar_group_in_place) else member.branch,
    ).joinToString(" · ")
    Row(
        Modifier.fillMaxWidth()
            .then(if (pr != null) Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.bar_view_pr), onClick = onOpen) else Modifier)
            .heightIn(min = 56.dp)
            .padding(start = LodySpacing.lg + (member.depth * 14).dp, end = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        when {
            member.submodule -> Icon(LodyIcons.Branch, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.md))
            member.kind == "github" && member.repoFullName != null -> app.lody.android.home.RepositoryIcon(member.repoFullName, LodyIconSize.md)
            else -> Icon(LodyIcons.Folder, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.md))
        }
        Column(Modifier.weight(1f)) {
            Text(member.identity, style = type.subhead.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Row(horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs), verticalAlignment = Alignment.CenterVertically) {
                if (detail.isNotEmpty()) {
                    Text(detail, style = type.footnote, color = colors.textSecondary, maxLines = 1,
                        overflow = TextOverflow.MiddleEllipsis, modifier = Modifier.weight(1f, fill = false))
                }
                if (member.diffAdded != null && member.diffRemoved != null) {
                    val style = type.footnote.copy(fontFeatureSettings = "tnum")
                    Text("+${member.diffAdded}", style = style, color = colors.diffAddedText)
                    Text("−${member.diffRemoved}", style = style, color = colors.diffRemovedText)
                }
            }
        }
        if (pr != null) {
            app.lody.android.designsystem.LodyPullRequestIcon(pr.displayStatus, pr.ci)
            Text("#${pr.number}", style = type.subhead.copy(fontFeatureSettings = "tnum"), color = colors.textSecondary)
        } else if (member.branch != null && !member.inPlace) {
            IconButton(onClick = { onCopyBranch(member.branch) }) {
                Icon(LodyIcons.Copy, contentDescription = stringResource(R.string.bar_copy_branch),
                    tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
            }
        }
    }
}

/**
 * Web's primary action + chevron as one neutral capsule with a soft internal divider: the top
 * action runs on tap (with a confirm haptic); the chevron's menu holds the rest in priority order.
 * Its label never truncates.
 */
@Composable
private fun ActionSplit(actions: List<SessionInfoBar.Action>, onAction: (SessionInfoBar.Action) -> Unit, pending: Boolean = false) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    var open by remember { mutableStateOf(false) }
    val first = actions.first()
    val more = stringResource(R.string.bar_more)
    Box {
        Row(
            Modifier.barCapsule(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = {
                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.Confirm)
                    onAction(first)
                },
                enabled = !pending,
                modifier = Modifier.fillMaxHeight().defaultMinSize(minWidth = 1.dp, minHeight = 1.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = colors.textPrimary),
                contentPadding = PaddingValues(start = LodySpacing.md, end = if (actions.size > 1) LodySpacing.sm else LodySpacing.md),
                elevation = null,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                    if (pending) app.lody.android.designsystem.LodyLoadingIndicator(modifier = Modifier.size(LodyIconSize.sm))
                    val label = if (pending) stringResource(if (first == SessionInfoBar.Action.Merge) R.string.bar_merge_pending else R.string.bar_ready_pending) else actionTitle(first)
                    Text(label, style = type.subhead, color = colors.textPrimary, maxLines = 1)
                    if (!pending && first == SessionInfoBar.Action.Merge && actions.size == 1) {
                        Icon(LodyIcons.Expand, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
                    }
                }
            }
            if (actions.size > 1) {
                Box(Modifier.width(0.5.dp).height(LodyIconSize.sm).background(colors.borderStrong))
                LodyFilledIconButton(
                    onClick = { open = true },
                    modifier = Modifier.fillMaxHeight().width(LodyIconSize.sm + LodySpacing.sm * 2)
                        .semantics { contentDescription = more },
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = androidx.compose.ui.graphics.Color.Transparent, contentColor = colors.iconSecondary,
                    ),
                ) {
                    Icon(LodyIcons.Expand, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
                }
            }
        }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            for (action in actions.drop(1)) {
                MoreMenuItem(
                    text = { Text(actionTitle(action), style = type.body, color = colors.textPrimary) },
                    leadingIcon = { Icon(actionIcon(action), contentDescription = null, modifier = Modifier.size(LodyIconSize.md)) },
                    onClick = {
                        open = false
                        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.Confirm)
                        onAction(action)
                    },
                )
            }
        }
    }
}

@Composable
private fun actionTitle(action: SessionInfoBar.Action): String = stringResource(
    when (action) {
        SessionInfoBar.Action.CreatePr -> R.string.bar_action_create_pr
        SessionInfoBar.Action.CreateDraftPr -> R.string.bar_action_create_draft_pr
        SessionInfoBar.Action.CommitAndPush -> R.string.bar_action_commit_and_push
        SessionInfoBar.Action.ResolveConflicts -> R.string.bar_action_resolve_conflicts
        SessionInfoBar.Action.FixCi -> R.string.bar_action_fix_ci_errors
    SessionInfoBar.Action.ReadyForReview -> R.string.bar_action_ready_for_review
    SessionInfoBar.Action.Merge -> R.string.bar_action_merge
    SessionInfoBar.Action.AutoDeliver -> R.string.bar_action_auto_deliver
    },
)

private fun actionIcon(action: SessionInfoBar.Action): ImageVector = when (action) {
    SessionInfoBar.Action.CreatePr -> LodyIcons.PullRequest
    SessionInfoBar.Action.CreateDraftPr -> LodyIcons.PullRequestDraft
    SessionInfoBar.Action.CommitAndPush -> LodyIcons.Send
    SessionInfoBar.Action.ResolveConflicts -> LodyIcons.Merge
    SessionInfoBar.Action.FixCi -> LodyIcons.Check
    SessionInfoBar.Action.ReadyForReview -> LodyIcons.Eye
    SessionInfoBar.Action.Merge -> LodyIcons.Merge
    SessionInfoBar.Action.AutoDeliver -> LodyIcons.Send
}

private class WriteTexts(
    val mergePending: String, val mergeDone: String, val mergeError: String,
    val readyError: String,
    val errors: Map<String, String>,
)

private val WriteErrors = listOf("not_mergeable", "head_changed", "authorization_required", "merge_unknown", "ready_unknown", "not_open", "forbidden")

private fun writeErrorText(code: String): Int = when (code) {
    "not_mergeable" -> R.string.bar_error_not_mergeable
    "head_changed" -> R.string.bar_error_head_changed
    "authorization_required" -> R.string.bar_error_authorization_required
    "merge_unknown" -> R.string.bar_error_merge_unknown
    "ready_unknown" -> R.string.bar_error_ready_unknown
    "not_open" -> R.string.bar_error_not_open
    else -> R.string.bar_error_forbidden
}

/**
 * Merging cannot be undone, so choosing the method is also the confirmation: a native sheet
 * with web's three methods and their descriptions, the last one used first.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MergeSheet(title: String, preferred: String, onDismiss: () -> Unit, onMerge: (String) -> Unit) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val methods = listOf(
        Triple("merge", R.string.bar_merge_merge, R.string.bar_merge_merge_desc),
        Triple("squash", R.string.bar_merge_squash, R.string.bar_merge_squash_desc),
        Triple("rebase", R.string.bar_merge_rebase, R.string.bar_merge_rebase_desc),
    ).sortedByDescending { it.first == preferred }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = colors.bgBase) {
        Column(Modifier.padding(bottom = LodySpacing.lg)) {
            Text(title, style = type.headline, color = colors.textPrimary, modifier = Modifier.padding(horizontal = LodySpacing.lg))
            Text(stringResource(R.string.bar_merge_message), style = type.footnote, color = colors.textSecondary,
                modifier = Modifier.padding(horizontal = LodySpacing.lg, vertical = LodySpacing.xs))
            for ((method, label, description) in methods) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = LodySize.listRow)
                        .clickable(role = Role.Button) { onMerge(method) }
                        .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                ) {
                    // Each method its own glyph, as iOS #2556: merge commit, squash, rebase.
                    val glyph = when (method) { "squash" -> LodyIcons.Squash; "rebase" -> LodyIcons.Rebase; else -> LodyIcons.Merge }
                    Icon(glyph, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.md))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(label), style = type.body, color = colors.textPrimary)
                        Text(stringResource(description), style = type.footnote, color = colors.textSecondary)
                    }
                    if (method == preferred) Icon(LodyIcons.Check, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
                }
            }
        }
    }
}

/** Which PR panel was opened from [ChatActionBar] (kept at [ChatScreen] scope outside `FirstThatFits`). */
private sealed interface ActionBarPullRequest {
    data object Primary : ActionBarPullRequest
    data class GroupMember(val memberId: String) : ActionBarPullRequest
}

/** What the PR panel shows: the PR, its head branch and ±lines, and the URL it opens. */
internal data class PullRequestView(
    val pr: CatalogPullRequest,
    val branch: String,
    val added: Int,
    val removed: Int,
    val url: String,
) {
    companion object {
        /** The session's own PR, described by the action bar. */
        fun of(bar: SessionInfoBar, pr: CatalogPullRequest) = PullRequestView(pr, bar.branch, bar.added, bar.removed, pr.url ?: bar.pullRequestUrl)
    }
}

@Composable
private fun ciVerdict(ci: String?): String? = when (ci) {
    "s" -> stringResource(R.string.bar_ci_s)
    "f" -> stringResource(R.string.bar_ci_f)
    "e" -> stringResource(R.string.bar_ci_e)
    "p" -> stringResource(R.string.bar_ci_p)
    "x" -> stringResource(R.string.home_ci_expected)
    else -> null
}

/**
 * What the PR panel may do, from the conversation (web's mobile PR tab): Merge while the PR is
 * open — [onMerge] opens [MergeSheet], whose method choice is the confirmation — and, once
 * merged, Delete branch while the PR's own head branch still exists. Both go straight to GitHub
 * and are never retried; [deleteBranch] reports through the screen's snackbar and outlives the sheet.
 */
internal class PullRequestPanel(
    val canMerge: Boolean,
    val merging: Boolean,
    val onMerge: () -> Unit,
    val branchExists: suspend () -> Boolean?,
    val deleteBranch: (done: (Boolean) -> Unit) -> Unit,
)

/**
 * The PR panel the context capsule opens: a native bottom sheet with what the catalog knows (state,
 * CI, conflicts, branch, ±diff), opening the PR on GitHub and copying the branch, plus Merge (with
 * the method sheet) while open and Delete branch once merged. iOS opens its native PR page as a sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PullRequestSheet(
    reference: CatalogPullRequest,
    catalogView: PullRequestView?,
    repository: ChatRepository,
    scope: RuntimeScope,
    panelFor: (CatalogPullRequest) -> PullRequestPanel,
    onCopied: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val link = PullRequestLink(reference.repository, reference.number)
    val details = rememberPullRequestRead(scope, link) { repository.pullRequestDetails(scope, link.repository, link.number) }
    val comments = rememberPullRequestRead(scope, link) { repository.pullRequestComments(scope, link.repository, link.number) }
    val current = (details as? AutoRefreshState.Ready)?.value
    // Keep catalog actions available immediately. Other links require a successful PR read.
    val view = catalogView ?: PullRequestView(
        current?.let { PullRequestQueue.withDetail(reference, it.status, it.merge) } ?: reference,
        current?.branch.orEmpty(), current?.added ?: 0, current?.removed ?: 0, reference.url ?: link.url,
    )
    val panel = if (catalogView != null || current != null) panelFor(view.pr) else null
    val verdict = ciVerdict(reference.ci)
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val copied = stringResource(R.string.bar_branch_copied)
    val pr = view.pr
    val state = when (pr.displayStatus) {
        "queued" -> R.string.home_pr_queued
        "merged" -> R.string.home_pr_merged
        "closed" -> R.string.home_pr_closed
        "draft" -> R.string.home_pr_draft
        "open" -> R.string.home_pr_open
        else -> null
    }?.let { stringResource(it) }
    // Web probes the head branch only once merged; unknown keeps Delete branch hidden.
    var branchExists by remember(pr.repository, pr.number) { mutableStateOf<Boolean?>(null) }
    var deleting by remember(pr.repository, pr.number) { mutableStateOf(false) }
    var confirmingDelete by remember { mutableStateOf(false) }
    if (panel != null && pr.status == "merged") LaunchedEffect(pr.repository, pr.number) {
        branchExists = try { panel.branchExists() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
    }
    if (confirmingDelete && panel != null) AlertDialog(
        onDismissRequest = { confirmingDelete = false },
        title = { Text(stringResource(R.string.pr_delete_branch_title)) },
        text = { Text(stringResource(R.string.pr_delete_branch_message, view.branch)) },
        confirmButton = {
            TextButton(onClick = {
                confirmingDelete = false
                deleting = true
                panel.deleteBranch { deleted ->
                    deleting = false
                    if (deleted) branchExists = false
                }
            }) { Text(stringResource(R.string.pr_delete_branch), color = colors.dangerDefault) }
        },
        dismissButton = { TextButton(onClick = { confirmingDelete = false }) { Text(stringResource(R.string.pr_delete_branch_cancel)) } },
    )
    val body: @Composable () -> Unit = {
        Column(Modifier.padding(horizontal = LodySpacing.lg).padding(bottom = LodySpacing.xl), verticalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                app.lody.android.designsystem.LodyPullRequestIcon(pr.displayStatus, pr.ci, size = LodyIconSize.lg)
                Column(Modifier.weight(1f)) {
                    Text("${pr.repository} #${pr.number}", style = type.headline, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(state, verdict, if (pr.merge == "d") stringResource(R.string.bar_conflicts) else null).joinToString(" · "),
                        style = type.footnote, color = colors.textSecondary)
                }
            }
            if (view.branch.isNotEmpty() || view.added + view.removed > 0) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                    Icon(LodyIcons.Branch, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
                    Text(view.branch, style = type.subhead, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis, modifier = Modifier.weight(1f))
                    if (view.added + view.removed > 0) {
                        val style = type.subhead.copy(fontFeatureSettings = "tnum")
                        Text("+${view.added}", style = style, color = colors.diffAddedText)
                        Text("−${view.removed}", style = style, color = colors.diffRemovedText)
                    }
                }
            }
            if (panel != null && pr.displayStatus == "open") {
                Button(
                    onClick = { onDismiss(); panel.onMerge() },
                    enabled = panel.canMerge,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (panel.merging) CircularProgressIndicator(Modifier.size(LodyIconSize.sm), strokeWidth = 2.dp, color = LocalContentColor.current)
                    else Icon(LodyIcons.Merge, contentDescription = null, modifier = Modifier.size(LodyIconSize.sm))
                    Spacer(Modifier.width(LodySpacing.xs))
                    Text(stringResource(if (panel.merging) R.string.bar_merge_pending else R.string.pr_merge), style = type.subhead)
                    Spacer(Modifier.width(LodySpacing.xs))
                    Icon(LodyIcons.Expand, contentDescription = null, modifier = Modifier.size(LodyIconSize.sm))
                }
            }
            if (panel != null && pr.status == "merged" && view.branch.isNotEmpty() && (branchExists == true || deleting)) {
                Button(
                    onClick = { confirmingDelete = true },
                    enabled = !deleting,
                    colors = ButtonDefaults.buttonColors(containerColor = colors.fillSecondary, contentColor = colors.dangerDefault),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (deleting) CircularProgressIndicator(Modifier.size(LodyIconSize.sm), strokeWidth = 2.dp, color = LocalContentColor.current)
                    else Icon(LodyIcons.Trash, contentDescription = null, modifier = Modifier.size(LodyIconSize.sm))
                    Spacer(Modifier.width(LodySpacing.xs))
                    Text(stringResource(if (deleting) R.string.pr_deleting_branch else R.string.pr_delete_branch), style = type.subhead)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                Button(
                    onClick = { onDismiss(); uri.openUri(view.url) },
                    colors = ButtonDefaults.buttonColors(containerColor = colors.fillSecondary, contentColor = colors.textPrimary),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(LodyIcons.ExternalLink, contentDescription = null, modifier = Modifier.size(LodyIconSize.sm))
                    Spacer(Modifier.width(LodySpacing.xs))
                    Text(stringResource(R.string.bar_open_github), style = type.subhead)
                }
                if (view.branch.isNotEmpty()) {
                    Button(
                        onClick = {
                            clipboard.setText(androidx.compose.ui.text.AnnotatedString(view.branch))
                            onCopied(copied)
                            onDismiss()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = colors.fillSecondary, contentColor = colors.textPrimary),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(LodyIcons.Copy, contentDescription = null, modifier = Modifier.size(LodyIconSize.sm))
                        Spacer(Modifier.width(LodySpacing.xs))
                        Text(stringResource(R.string.bar_copy_branch), style = type.subhead)
                    }
                }
            }
        }
    }
    app.lody.android.home.LodyAdaptiveSheet(onDismiss = onDismiss) { modifier ->
        PullRequestDiscussion(modifier, link, details, comments, body)
    }
}

/** Preview copy resolved in composition, for messages raised from coroutines. */
private class PreviewTexts(
    val unsupported: String, val unauthorized: String, val generic: String,
    val stopped: String, val stoppedWithProcess: String, val stopFailed: String, val failed: String,
) {
    fun error(code: String, message: String?): String = when (code) {
        "unsupported" -> unsupported
        "unauthorized", "backend_rejected" -> unauthorized
        else -> message?.takeIf { it.isNotBlank() } ?: generic
    }
}

/**
 * Pure anti-double-click guard for in-flight `retryPendingInput` requests: returns the updated
 * active ID set and `true` only if [inputId] was not already recovering.
 */
internal fun beginPendingRecovery(ids: Set<String>, inputId: String): Pair<Set<String>, Boolean> =
    if (inputId in ids) ids to false else (ids + inputId) to true

/** Removes [inputId] from the in-flight recovery set after the request settles or fails. */
internal fun finishPendingRecovery(ids: Set<String>, inputId: String): Set<String> =
    ids - inputId

private val GenuiOpenFileLineSuffix = Regex(
    "(?::\\d+(?:(?:-|:)\\d+)?|:L\\d+(?:C\\d+)?(?:-L?\\d+(?:C\\d+)?)?|#L\\d+(?:C\\d+)?(?:-L?\\d+(?:C\\d+)?)?)$",
    RegexOption.IGNORE_CASE,
)

/** Resolves a `lody.openFile` target (including `:line`, `:line-endLine`, and `#L` anchors) to the preview file path. */
internal fun resolveGenuiPreviewFilePath(target: String): String =
    ChatFileLink.parse(target)?.path ?: target.replace(GenuiOpenFileLineSuffix, "")
