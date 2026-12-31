// New session using the existing scoped cloud runtime.
//
// Follows web's mobile new-chat page (`mobile-new-chat-sheet.tsx`, `mobile-inline-picker.tsx`,
// `mobile-run-config-sheet.tsx`), checked by driving its Storybook stories: computer and project
// are full-width lines whose options expand in place below them, one layer in (15sp
// secondary ink, the chosen row on a soft accent fill); then the worktree chip for local projects
// (with its base-branch line while on) or the branch line for GitHub projects; then the composer
// (+, the run-config chip, send; no @, as web and iOS). The
// assistant lives in the run-config chip's sheet, not on the page. Styled like iOS: no fills on
// lines, lists nested under their line, computers with OS icons.
//
// Text creation and dispatch use the same workspace lease as the catalog.

package app.lody.android.create

import app.lody.android.designsystem.LodyFilledIconButton
import app.lody.android.designsystem.dismissOnPreImeBack
import app.lody.android.designsystem.drawInlineTextPills
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll

import androidx.compose.foundation.selection.toggleable

import app.lody.android.designsystem.LodyIconButton as IconButton
import app.lody.android.designsystem.LodyTextButton as TextButton

import app.lody.android.chat.ComposerAddMenu
import app.lody.android.chat.ComposerAttachmentStrip
import app.lody.android.chat.ComposerMcpState
import app.lody.android.chat.PendingAttachment
import app.lody.android.chat.preview
import app.lody.android.chat.SessionAttachmentUploads
import app.lody.android.chat.SessionMcpSelection
import app.lody.android.designsystem.shadow
import app.lody.android.home.AgentMark
import app.lody.android.runtime.AgentRole

import app.lody.android.designsystem.LodyElevations
import app.lody.android.designsystem.lodyFloatingSurface

import androidx.compose.ui.draw.dropShadow

import androidx.compose.ui.text.withStyle

import androidx.compose.ui.text.buildAnnotatedString

import androidx.compose.ui.text.SpanStyle

import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures

import androidx.compose.animation.animateContentSize

import app.lody.android.runtime.*
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.OutlinedTextField
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.CancellationException
import java.util.UUID

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import app.lody.android.cloud.CloudMachineComposerStrip
import app.lody.android.cloud.CloudMachineDisplayInfo
import app.lody.android.cloud.CloudMachineDisplayState
import app.lody.android.cloud.CloudMachineFormatting
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.firstrun.FirstRunPrompts
import app.lody.android.runtime.CatalogProject
import app.lody.android.runtime.CatalogSnapshot
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import androidx.compose.runtime.snapshotFlow

/** Height the starter prompts need together with the computer and project lines under them. */
private val STARTER_PROMPTS_ROOM = 300.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateSessionScreen(
    snapshot: CatalogSnapshot?,
    repository: CreationService,
    runtimeScope: RuntimeScope,
    onSubmit: (CreateRequest) -> Unit,
    onBack: () -> Unit,
    /** The page was closed while its attachments were uploading: send, but do not navigate. */
    onSubmitAfterLeaving: (CreateRequest) -> Unit = onSubmit,
    persistDraft: Boolean = false,
    initialPrompt: String? = null,
    initialProjectId: String? = null,
    /** Starts on this computer with no project, whatever was used last. */
    initialMachineId: String? = null,
    /** The workspace is known to have no conversation yet: offer prompts for the first one. */
    starterPrompts: Boolean = false,
    promptSeedKey: Int = 0,
    titleOverride: String? = null,
    headerContent: (@Composable () -> Unit)? = null,
    initialShareUris: List<android.net.Uri> = emptyList(),
    initialShareMimeType: String? = null,
    initialShareHasUnsafeUris: Boolean = false,
    shareSeedKey: String? = null,
    allowPlaintextAttachmentCache: Boolean = persistDraft,
    projectAdding: app.lody.android.home.ProjectAdding? = null,
) {
    val dismissKeyboard = rememberKeyboardDismissal()
    val colors = LodyTheme.colors
    // Multi-repository projects (web Project groups), read once; listed as projects pinned to
    // their local members' computer or to none. One that cannot run (two computers) is left out.
    var groups by remember(runtimeScope) { mutableStateOf<List<ProjectGroup>>(emptyList()) }
    var groupsLoaded by remember(runtimeScope) { mutableStateOf(false) }
    LaunchedEffect(runtimeScope) {
        groupsLoaded = false
        try {
            groups = try { repository.projectGroups(runtimeScope) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { emptyList() }
        } finally {
            groupsLoaded = true
        }
    }
    val runnable = groups.filter { !it.conflict && it.members.size > 1 }
    val groupProjects = runnable.map { group ->
        CatalogProject(
            CreateSessionModel.GROUP_PREFIX + group.id, group.machineId.orEmpty(), group.name,
            androidx.compose.ui.res.pluralStringResource(R.plurals.create_group_members, group.members.size, group.members.size),
        )
    }
    var extraProjects by remember(runtimeScope) { mutableStateOf<List<CatalogProject>>(emptyList()) }
    var projectVisibility by remember(runtimeScope) { mutableStateOf<CreateProjectVisibility?>(null) }
    var visibilityLoaded by remember(runtimeScope) { mutableStateOf(false) }
    val base = snapshot ?: CatalogSnapshot(0, emptyList(), emptyList(), emptyList())
    val context = androidx.compose.ui.platform.LocalContext.current
    val application = context.applicationContext as app.lody.android.LodyApplication
    val cloudRepo = remember(application) { runCatching { application.cloudMachines }.getOrNull() }
    val cloudInfoMap by remember(cloudRepo, runtimeScope.workspaceId) {
        cloudRepo?.observeDisplayInfo(runtimeScope.workspaceId) ?: kotlinx.coroutines.flow.emptyFlow()
    }.collectAsState(initial = emptyMap())
    val readyCloudNames = remember(cloudInfoMap) {
        cloudInfoMap.filterValues { it.isReadyForNewChat }.mapValues { it.value.displayName }
    }
    val catalog = CreateSessionModel.catalogWith(
        base = base,
        added = extraProjects,
        groups = groupProjects,
        readyCloudNames = readyCloudNames,
        userId = runtimeScope.accountId,
        workspaceId = runtimeScope.workspaceId,
        visibility = projectVisibility,
    )
    // A cloud machine may be explicitly selected before the first catalog revision.
    var target by remember(runtimeScope, initialProjectId) {
        val baseTarget = CreateSessionModel.initial(catalog)
        val seeded = if (!initialProjectId.isNullOrBlank()) {
            val matchedLocal = catalog.projects.firstOrNull { it.id == initialProjectId }
            when {
                matchedLocal != null -> baseTarget.copy(
                    chat = false,
                    projectId = matchedLocal.id,
                    machineId = matchedLocal.machineId.takeIf { it.isNotEmpty() } ?: baseTarget.machineId,
                )
                initialProjectId.startsWith("github:") -> baseTarget.copy(
                    chat = false,
                    projectId = initialProjectId,
                )
                else -> baseTarget
            }
        } else if (initialMachineId != null) {
            baseTarget.copy(chat = true, projectId = null, machineId = initialMachineId, worktree = false)
        } else baseTarget
        mutableStateOf(seeded)
    }
    val draftContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    var userEditedPrompt by remember { mutableStateOf(false) }
    val held = remember(runtimeScope) { if (initialPrompt == null && shareSeedKey == null) HeldCreations.take(runtimeScope) else null }
    var prompt by rememberSaveable {
        mutableStateOf(
            initialPrompt
                ?: held?.prompt
                ?: if (persistDraft) app.lody.android.chat.ComposerDrafts.read(draftContext, runtimeScope, app.lody.android.chat.ComposerDrafts.CREATE) else "",
        )
    }
    LaunchedEffect(promptSeedKey, initialPrompt) {
        if (initialPrompt != null && !userEditedPrompt) {
            prompt = initialPrompt
        }
    }
    // The typed new-chat text stays on the device until a chat is started with it.
    var draftSubmitted by remember { mutableStateOf(false) }
    LaunchedEffect(runtimeScope, prompt, draftSubmitted) {
        if (persistDraft && initialPrompt == null && !draftSubmitted) app.lody.android.chat.ComposerDrafts.write(draftContext, runtimeScope, app.lody.android.chat.ComposerDrafts.CREATE, prompt)
    }
    // The field with its caret and IME composition; the @ panel reads the trigger at the caret.
    var field by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(prompt, androidx.compose.ui.text.TextRange(prompt.length))) }
    LaunchedEffect(prompt) {
        if (field.text != prompt) field = androidx.compose.ui.text.input.TextFieldValue(prompt, androidx.compose.ui.text.TextRange(prompt.length))
    }
    var composerFocused by remember { mutableStateOf(false) }
    val composerFocusRequester = remember { androidx.compose.ui.focus.FocusRequester() }
    // @ references: the catalogs, the panel's levels, and Role labels to resolve at send.
    val mentions = app.lody.android.chat.rememberMentionState(runtimeScope)
    var runConfig by remember { mutableStateOf(false) }
    var openContext by remember { mutableStateOf<String?>(null) }
    var inspectedQuota by remember { mutableStateOf<MachineAgentQuotaItem?>(null) }
    var machinePresence by remember(runtimeScope) { mutableStateOf(MachinePresenceInfo()) }
    var projectPickerOpen by remember { mutableStateOf(false) }
    var browseFolderOpen by remember { mutableStateOf(false) }
    var searchFocused by remember { mutableStateOf(false) }
    val coverComposer = searchFocused && WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var attachments by remember(runtimeScope) { mutableStateOf(held?.attachments.orEmpty()) }
    var importingShare by remember(shareSeedKey) { mutableStateOf(initialShareUris.isNotEmpty()) }
    val uploadFailed = stringResource(R.string.chat_attach_failed)
    val attachUnreadable = stringResource(R.string.chat_attach_unreadable)
    val draftTitle = stringResource(R.string.create_title)
    val resources = androidx.compose.ui.platform.LocalResources.current
    val attachLimit = stringResource(R.string.chat_attach_limit)
    var attachMenu by remember { mutableStateOf(false) }
    // Only a plaintext composer keeps picked pictures on disk for its waiting bubble (iOS temp copy).
    val attachmentImports = remember(context, allowPlaintextAttachmentCache) {
        if (allowPlaintextAttachmentCache) SessionAttachmentUploads.importsDir(context) else null
    }
    val latestAttachments = androidx.compose.runtime.rememberUpdatedState(attachments)
    val latestSubmitted = androidx.compose.runtime.rememberUpdatedState(draftSubmitted)
    // An upload in flight belongs to the application and outlives this page.
    val sending = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    val left = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            left.set(true)
            // The next new chat must not show the text this one is still sending.
            if (sending.get() && persistDraft) app.lody.android.chat.ComposerDrafts.write(draftContext, runtimeScope, app.lody.android.chat.ComposerDrafts.CREATE, "")
        }
    }
    androidx.compose.runtime.DisposableEffect(attachmentImports) {
        onDispose {
            if (sending.get()) return@onDispose
            val dir = attachmentImports ?: return@onDispose
            if (!latestSubmitted.value && latestAttachments.value.isNotEmpty()) {
                val leftovers = latestAttachments.value
                application.applicationScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    SessionAttachmentUploads.discard(leftovers, dir)
                }
            }
        }
    }
    suspend fun ingestAttachmentUris(
        uris: List<android.net.Uri>,
        image: Boolean,
        fallbackMime: String = "",
        hadUnsafeUris: Boolean = false,
    ) {
        val picked = if (uris.isEmpty()) {
            emptyList()
        } else {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val described = mutableListOf<PendingAttachment>()
                for (uri in uris) {
                    try {
                        SessionAttachmentUploads.describe(
                            context.contentResolver,
                            uri,
                            image,
                            imports = attachmentImports,
                            fallbackMime = fallbackMime,
                        )?.let(described::add)
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                    }
                }
                described
            }
        }
        val oversized = picked.filter(SessionAttachmentUploads::oversized)
        val merged = attachments + (picked - oversized.toSet())
        val kept = merged.filter { it.image }.take(8) + merged.filter { !it.image }.take(8)
        val keptIds = kept.mapTo(mutableSetOf()) { it.id }
        val dropped = picked.filterNot { it.id in keptIds }
        attachmentImports?.let { dir ->
            application.applicationScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                SessionAttachmentUploads.discard(dropped, dir)
            }
        }
        attachments = merged.filter { it in kept }
        if (oversized.isNotEmpty()) {
            snackbar.showSnackbar(resources.getString(R.string.chat_attach_too_large, SessionAttachmentUploads.FILE_LIMIT_MB, oversized.first().name))
        } else if (kept.size < merged.size) {
            snackbar.showSnackbar(attachLimit)
        } else if (picked.size < uris.size || hadUnsafeUris) {
            snackbar.showSnackbar(attachUnreadable)
        }
    }
    val addAttachments: (List<android.net.Uri>, Boolean) -> Unit = { uris, image ->
        scope.launch { ingestAttachmentUris(uris, image) }
    }
    LaunchedEffect(shareSeedKey) {
        if (shareSeedKey == null) return@LaunchedEffect
        if (initialShareUris.isEmpty() && !initialShareHasUnsafeUris) {
            importingShare = false
            return@LaunchedEffect
        }
        importingShare = initialShareUris.isNotEmpty()
        try {
            ingestAttachmentUris(
                uris = initialShareUris,
                image = initialShareMimeType?.startsWith("image/", ignoreCase = true) == true,
                fallbackMime = initialShareMimeType.orEmpty(),
                hadUnsafeUris = initialShareHasUnsafeUris,
            )
        } finally {
            importingShare = false
        }
    }
    val photoPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia(8),
    ) { addAttachments(it, true) }
    val filePicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments(),
    ) { addAttachments(it, false) }
    var options by remember(runtimeScope) { mutableStateOf<CreationOptions?>(null) }
    var cloudWakeBusy by remember(runtimeScope, target.machineId) { mutableStateOf(false) }
    var targetChosen by remember(runtimeScope) { mutableStateOf(initialMachineId != null) }
    var onlineMachines by remember(runtimeScope) { mutableStateOf<Set<String>?>(null) }
    var optionsFresh by remember(runtimeScope) { mutableStateOf(false) }
    var agentId by rememberSaveable { mutableStateOf<String?>(null) }
    var modelId by rememberSaveable { mutableStateOf<String?>(null) }
    var modeId by rememberSaveable { mutableStateOf<String?>(null) }
    var effort by rememberSaveable { mutableStateOf<String?>(null) }
    // Agent Roles (web chat landing): listed once per runtime; the picked Role names the
    // composer only while it is still what will run (`CreateSessionModel.roleApplied`).
    var roles by remember(runtimeScope) { mutableStateOf<List<AgentRole>?>(null) }
    var roleId by rememberSaveable { mutableStateOf<String?>(null) }
    // Workspace MCP servers & per-project defaults; user edits are scoped to the selected project.
    var mcpCatalog by remember(runtimeScope) { mutableStateOf<McpCatalog?>(null) }
    val mcpProjectId = target.projectId.takeUnless { target.chat }
    val mcpProjectKey = SessionMcpSelection.projectKey(mcpProjectId)
    var mcpOverride by remember(runtimeScope, mcpProjectKey) { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(runtimeScope) {
        mcpCatalog = null
        try {
            repository.observeMcpCatalog(runtimeScope).collect { loaded ->
                if (loaded != null) mcpCatalog = loaded
            }
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { }
    }
    val selectedMcpIds = SessionMcpSelection.resolveSelected(
        catalog = mcpCatalog,
        override = mcpOverride,
        persisted = null,
        existingSession = false,
        projectId = mcpProjectId,
    )
    // Device-local: the last target, last selection per computer, and recently used configurations.
    val prefsWriteMutex = remember(runtimeScope) { Mutex() }
    val pendingPrefsTransforms = remember(runtimeScope) { mutableListOf<(RunConfigPrefs) -> RunConfigPrefs>() }
    var prefsWriteSeq by remember(runtimeScope) { mutableIntStateOf(0) }
    var runPrefs by remember(runtimeScope) { mutableStateOf<RunConfigPrefs?>(null) }
    fun schedulePrefsWrite(value: RunConfigPrefs) {
        val seq = ++prefsWriteSeq
        // Outlives the page, which closes as the chat opens or returns.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                prefsWriteMutex.withLock {
                    if (seq == prefsWriteSeq) {
                        try { repository.saveRunConfigs(runtimeScope, value) }
                        catch (_: Exception) { /* A failed write only loses the default. */ }
                    }
                }
            }
        }
    }
    fun updatePrefs(transform: (RunConfigPrefs) -> RunConfigPrefs) {
        val current = runPrefs
        if (current != null) {
            val next = transform(current)
            runPrefs = next
            schedulePrefsWrite(next)
        } else {
            pendingPrefsTransforms.add(transform)
            val transformsSnapshot = pendingPrefsTransforms.toList()
            val seq = ++prefsWriteSeq
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                withContext(NonCancellable) {
                    prefsWriteMutex.withLock {
                        if (seq == prefsWriteSeq) {
                            val loaded = try { repository.runConfigs(runtimeScope) ?: RunConfigPrefs() }
                            catch (_: Exception) { RunConfigPrefs() }
                            val merged = transformsSnapshot.fold(loaded) { acc, fn -> fn(acc) }
                            try { repository.saveRunConfigs(runtimeScope, merged) }
                            catch (_: Exception) { /* A failed write only loses the default. */ }
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(runtimeScope) {
        val loaded = try { repository.runConfigs(runtimeScope) ?: RunConfigPrefs() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { RunConfigPrefs() }
        if (pendingPrefsTransforms.isNotEmpty()) {
            val merged = pendingPrefsTransforms.fold(loaded) { acc, fn -> fn(acc) }
            pendingPrefsTransforms.clear()
            runPrefs = merged
            schedulePrefsWrite(merged)
        } else {
            runPrefs = loaded
        }
    }
    var targetRestored by remember(runtimeScope, catalog.revision == 0L) { mutableStateOf(false) }
    LaunchedEffect(runtimeScope, catalog.revision == 0L, groupsLoaded, visibilityLoaded, runPrefs != null) {
        if (targetRestored) return@LaunchedEffect
        val prefs = runPrefs ?: return@LaunchedEffect
        if (targetChosen) {
            targetRestored = true
            return@LaunchedEffect
        }
        val saved = prefs.lastTarget
        if (saved == null) {
            target = CreateSessionModel.initial(catalog)
            targetRestored = true
            return@LaunchedEffect
        }
        if (catalog.revision == 0L && catalog.projects.isEmpty() && catalog.machineIds.isEmpty()) return@LaunchedEffect
        if (!saved.chat && CreateSessionModel.isGroup(saved.projectId) && !groupsLoaded && catalog.projects.none { it.id == saved.projectId }) {
            return@LaunchedEffect
        }
        if (!saved.chat && saved.projectId != null && !CreateSessionModel.isGithub(saved.projectId) &&
            !CreateSessionModel.isGroup(saved.projectId) && !visibilityLoaded && catalog.projects.none { it.id == saved.projectId }
        ) {
            return@LaunchedEffect
        }
        target = CreateSessionModel.restoreTarget(catalog, saved) ?: CreateSessionModel.initial(catalog)
        targetRestored = true
    }
    LaunchedEffect(runtimeScope, catalog.projects, target.projectId, target.chat, visibilityLoaded) {
        if (!visibilityLoaded) return@LaunchedEffect
        val id = target.projectId ?: return@LaunchedEffect
        if (target.chat || CreateSessionModel.isGithub(id) || CreateSessionModel.isGroup(id)) return@LaunchedEffect
        if (catalog.projects.none { it.id == id }) {
            target = target.copy(chat = true, projectId = null, worktree = false)
        }
    }
    LaunchedEffect(runtimeScope) {
        roles = null
        try { roles = repository.cachedRoles(runtimeScope) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* A missing/corrupt cache is a normal cold start. */ }
        // Refresh Roles on runtime readiness and catalog/Role changes, keeping cached/loaded rows across transient failures.
        try {
            repository.observeRoles(runtimeScope).collect { loaded ->
                if (loaded != null) roles = loaded
            }
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { }
    }
    val github = CreateSessionModel.isGithub(target.projectId) && !target.chat
    val project = catalog.projects.firstOrNull { it.id == target.projectId }
    val localProject = !target.chat && project != null && !github && !CreateSessionModel.isGroup(project.id)
    val localProjectId = project?.id?.takeIf { localProject }?.let { CreateSessionModel.localProjectId(target.machineId, it) }
    // A worktree session picks its base branch; a shared checkout keeps the project's own.
    val localWorktree = localProject && target.worktree && localProjectId != null
    val branchRepo = target.projectId.orEmpty().removePrefix("github:")
    // GitHub caches by repository; a local project by its catalog id. Null = no branch to remember.
    val branchKey = when {
        github -> branchRepo
        localProjectId != null -> "${target.machineId}:local:$localProjectId"
        else -> null
    }
    // Only a machine that advertises branch listing gets the line; an older or unknown daemon
    // keeps the old worktree behavior and never blocks Send on a call it cannot answer.
    val branchListingPossible = CreateSessionModel.supportsLocalBranchListing(catalog.machineCapabilities[target.machineId])
    // A local project keeps its branch row while the worktree is off, greyed like web's disabled
    // picker; only a worktree session actually sends the selector.
    val branchVisible = github || (localProject && branchListingPossible)
    var branches by remember(runtimeScope, branchKey) { mutableStateOf(BranchState()) }
    var branchLoading by remember(runtimeScope, branchKey) { mutableStateOf(false) }
    var branchFailed by remember(runtimeScope, branchKey) { mutableStateOf(false) }
    var branchPage by remember(runtimeScope, branchKey) { mutableStateOf(1) }
    var branchAttempt by remember(runtimeScope, branchKey) { mutableStateOf(0) }
    var localCursor by remember(runtimeScope, branchKey) { mutableStateOf<String?>(null) }
    val branch = branches.selected
    val sessionId = rememberSaveable { UUID.randomUUID().toString() }
    val turnId = rememberSaveable { UUID.randomUUID().toString() }
    var attempted by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val agents = options?.agents.orEmpty().filter { it.machineId == target.machineId }
    val agent = agents.firstOrNull { it.id == agentId } ?: agents.firstOrNull()
    val capability = options?.capability(agent)
    val roleItems = CreateSessionModel.roleItems(roles.orEmpty(), target.machineId, agents)
    var planPick by rememberSaveable(agent?.id) { mutableStateOf<Boolean?>(null) }
    var fastPick by rememberSaveable(agent?.id) { mutableStateOf<Boolean?>(null) }
    var extraOptionPicks by remember(runtimeScope, agent?.id) { mutableStateOf<Map<String, Any>>(emptyMap()) }
    var permissionOptionId by rememberSaveable { mutableStateOf<String?>(null) }
    var permissionOptionValue by rememberSaveable { mutableStateOf<String?>(null) }
    var runConfigUserEdited by remember(runtimeScope, target.machineId) { mutableStateOf(false) }
    val permissionPick = if (permissionOptionId != null && permissionOptionValue != null) permissionOptionId!! to permissionOptionValue!! else null
    val roleCandidate = roleItems.firstOrNull { it.role.id == roleId }
    val optionValues = CreateSessionModel.optionValues(
        capability,
        roleCandidate?.let { CreateSessionModel.roleChoice(it.target, capability?.reasoningEffortConfigId).options }.orEmpty(),
        modelId, planPick, fastPick, permissionPick, extraOptionPicks,
    )
    val activeRole = roleCandidate?.takeIf {
        CreateSessionModel.roleApplied(it, agent?.id, modelId, modeId, effort, optionValues, capability?.reasoningEffortConfigId)
    }
    val permission = capability?.permissionMode(modeId, optionValues)
    val targetCloudAwake = target.machineId?.let { cloudInfoMap[it] }?.let { it.displayState == CloudMachineDisplayState.AWAKE } ?: true
    LaunchedEffect(runtimeScope, agent?.id, optionsFresh, capability != null, targetCloudAwake) {
        val selected = agent ?: return@LaunchedEffect
        if (optionsFresh && targetCloudAwake) {
            try { repository.refreshCapability(runtimeScope, selected.id) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Cached choices remain usable for display. */ }
        }
    }
    // "Refresh <agent>" in the Agent options: Settings' refresh for the selected agent, offered
    // only where Settings offers it (owned, online, reviewed, not read-only).
    val agentRefresh = remember(repository, runtimeScope) { CreationAgentRefresh(repository, runtimeScope) }
    LaunchedEffect(agentRefresh) { repository.agentRefreshProgress(runtimeScope).collect(agentRefresh::onProgress) }
    val machineOnline = optionsFresh && target.machineId?.let { onlineMachines?.contains(it) } == true
    var refreshableAgents by remember(runtimeScope, target.machineId) { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(runtimeScope, target.machineId, machineOnline, runConfig) {
        val machine = target.machineId
        if (!runConfig || !machineOnline || machine == null) return@LaunchedEffect
        try { refreshableAgents = repository.refreshableAgents(runtimeScope, machine) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Unknown keeps the last answer; none hides the action. */ }
    }
    // The shared runtime refuses a GitHub creation without a branch, even for an empty repository.
    val branchReady = when {
        github -> branch.isNotBlank()
        localWorktree -> branches.canStartLocalWorktree(
            listingSupported = branchListingPossible,
            sleepingCloud = !targetCloudAwake && target.machineId?.let { cloudInfoMap[it]?.isReadyForNewChat } == true,
        )
        else -> true
    }
    val canSend = optionsFresh && agent != null && !attempted && !busy && !importingShare && branchReady
    val waitingText = stringResource(R.string.create_agent)
    LaunchedEffect(runtimeScope, target.machineId) {
        // A Role binds one machine's agent exactly, so another computer clears it (web).
        runConfigUserEdited = false
        agentId = null; modelId = null; modeId = null; effort = null; roleId = null; permissionOptionId = null; permissionOptionValue = null
        // Then the computer's last selection, once its agents (and live capabilities) are listed, unless edited meanwhile.
        val machine = target.machineId ?: return@LaunchedEffect
        snapshotFlow { runPrefs to options }.collect { (prefs, loaded) ->
            if (runConfigUserEdited) return@collect
            val saved = prefs?.machines?.get(machine) ?: return@collect
            val chosen = loaded?.agents?.firstOrNull { it.machineId == machine && it.id == saved.agentId }
            if (chosen == null) {
                if (loaded != null && agentId == saved.agentId && loaded.agents.any { it.machineId == machine }) {
                    agentId = null; modelId = null; modeId = null; effort = null; roleId = null; permissionOptionId = null; permissionOptionValue = null
                }
                return@collect
            }
            val applied = CreateSessionModel.applicable(saved, loaded.capability(chosen))
            agentId = applied.agentId
            modelId = applied.modelId
            modeId = applied.modeId
            effort = applied.effort
            permissionOptionId = applied.permissionOptionId
            permissionOptionValue = applied.permissionOptionValue
            roleId = applied.agentRoleId
        }
    }
    LaunchedEffect(runtimeScope) {
        machinePresence = MachinePresenceInfo()
        try {
            repository.observePresence(runtimeScope).collect { machinePresence = it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            machinePresence = MachinePresenceInfo()
        }
    }
    LaunchedEffect(runtimeScope) {
        optionsFresh = false
        options = null
        try { options = repository.cachedOptions(runtimeScope, null) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* A missing/corrupt cache is a normal cold start. */ }
        // Refresh on runtime/catalog/presence changes, never on a timer.
        try {
            repository.observeOptions(runtimeScope).collect { loaded ->
                onlineMachines = loaded?.onlineMachineIds
                optionsFresh = loaded != null && loaded.availability == "online"
                if (loaded != null) options = loaded
            }
        }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { optionsFresh = false; onlineMachines = null }
    }
    LaunchedEffect(runtimeScope, optionsFresh) {
        if (projectVisibility != null) return@LaunchedEffect
        try {
            val loaded = repository.projectVisibility(runtimeScope)
            if (loaded != null) projectVisibility = loaded
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Keep non-owned machines closed until a live read succeeds.
        } finally {
            visibilityLoaded = true
        }
    }
    LaunchedEffect(runtimeScope, options, optionsFresh, runPrefs != null, targetRestored) {
        val loaded = options ?: return@LaunchedEffect
        if (runPrefs == null || !targetRestored || targetChosen) return@LaunchedEffect
        // Never move a remembered target away from its computer based on stale cached options.
        if (runPrefs?.lastTarget != null && !optionsFresh) return@LaunchedEffect
        target = CreateSessionModel.withInitialAvailability(target, loaded, explicitlySelected = false)
    }
    // A cold start or a reconnecting machine fails the first local listing; retrying when the
    // runtime and presence settle keeps Send from staying disabled behind a collapsed picker.
    // GitHub listings do not depend on machine presence and keep their original keys.
    val branchEnvironment = if (localProject) optionsFresh to target.machineId?.let { onlineMachines?.contains(it) } else null
    LaunchedEffect(runtimeScope, branchKey, branchVisible, branchPage, branchAttempt, branchEnvironment) {
        if (!branchVisible || branchKey == null) return@LaunchedEffect
        val machineId = target.machineId
        val projectId = localProjectId
        if (!github && (machineId == null || projectId == null)) return@LaunchedEffect
        branchLoading = true
        // The failure flag stays set until the fetch succeeds: it keeps the footer (and its
        // retry loader) mounted through the retry even when a cached page is on screen.
        if (branchPage == 1 && branches.page == null) {
            try { branches = branches.restore(repository.cachedBranches(runtimeScope, branchKey)) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { }
        }
        try {
            val loaded = if (github) repository.branches(runtimeScope, branchRepo, branchPage)
            else repository.localBranches(runtimeScope, machineId ?: return@LaunchedEffect, projectId ?: return@LaunchedEffect, localCursor)
            branches = branches.accept(loaded, branchPage)
            branchFailed = false
            try { repository.cacheBranches(runtimeScope, branchKey, branches.page!!) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { branchFailed = true }
        finally { branchLoading = false }
    }
    // Turning the worktree off greys the branch row out; an expanded list closes with it.
    LaunchedEffect(github, localWorktree) {
        if (!github && !localWorktree && openContext == "branch") openContext = null
    }
    val send = {
        val chosen = agent
        if (canSend && !attempted && !busy && (prompt.isNotBlank() || attachments.isNotEmpty())) {
            attempted = true; busy = true
            val request = CreateRequest(
                // Role labels ("🧪 Reviewer") go out as their tokens (`@role:<id>`).
                sessionId, turnId, target.projectId.takeUnless { target.chat }, chosen.machineId, chosen.id, mentions.resolve(prompt), branch.takeIf { (github || localWorktree) && it.isNotBlank() }, target.worktree, modelId, modeId, effort,
                agentRoleId = activeRole?.role?.id,
                configOptionValues = optionValues,
                mcpServerIds = if (mcpOverride != null || mcpCatalog != null) selectedMcpIds else null,
                // An attachment-only first turn has no text; native supplies the draft title.
                title = draftTitle.takeIf { prompt.isBlank() },
                // The outbox sends this first turn after creating the session; these are its send fields.
                cliType = chosen.cliType,
                agentType = chosen.agentType,
                reasoningEffortConfigId = capability?.reasoningEffortConfigId,
            ).let { request ->
                // The first bubble shows the prompt as composed, chips included, not its tokens.
                val (shown, references) = mentions.shown(prompt)
                request.copy(displayText = shown, displayReferences = references)
            }
            dismissKeyboard()
            val picked = attachments
            // "Recently used" is recorded only when a chat is started; target + computer selection also update here.
            val startedSelection = RunSelection(
                agentId = chosen.id,
                modelId = modelId,
                modeId = modeId,
                effort = effort,
                permissionOptionId = permissionOptionId,
                permissionOptionValue = permissionOptionValue,
                agentRoleId = activeRole?.role?.id,
            )
            val startedAt = System.currentTimeMillis()
            val startedTarget = target
            updatePrefs { prefs ->
                CreateSessionModel.started(prefs, chosen.machineId, startedSelection, activeRole?.role?.id, startedAt, target = startedTarget)
            }
            val sentText = prompt
            sending.set(true)
            application.applicationScope.launch {
                val blocks = try {
                    if (picked.isEmpty()) emptyList() else application.attachments.upload(runtimeScope, sessionId, picked)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) {
                    sending.set(false)
                    if (left.get()) {
                        if (application.account.state.value.account?.id == runtimeScope.accountId) {
                            HeldCreations.keep(runtimeScope, HeldCreations.Held(sentText, picked))
                            android.widget.Toast.makeText(application, uploadFailed, android.widget.Toast.LENGTH_LONG).show()
                        }
                        return@launch
                    }
                    attempted = false; busy = false
                    snackbar.showSnackbar(uploadFailed)
                    return@launch
                }
                val ready = request.copy(attachments = blocks, previews = picked.map { it.preview() })
                if (left.get()) {
                    // Signed out meanwhile: nothing may be queued for the old account.
                    if (application.account.state.value.account?.id != runtimeScope.accountId) return@launch
                    cloudRepo?.ensureAwakeForExplicitAction(runtimeScope, chosen.machineId)
                    onSubmitAfterLeaving(ready)
                    return@launch
                }
                draftSubmitted = true
                if (persistDraft) app.lody.android.chat.ComposerDrafts.write(draftContext, runtimeScope, app.lody.android.chat.ComposerDrafts.CREATE, "")
                cloudRepo?.ensureAwakeForExplicitAction(runtimeScope, chosen.machineId)
                onSubmit(ready)
            }
        }
        Unit
    }


    fun applyPickedProject(picked: CatalogProject) {
        if (attempted) return
        val alreadyInCatalog = catalog.projects.any { it.id == picked.id }
        if (!alreadyInCatalog) {
            extraProjects = extraProjects.filterNot { it.id == picked.id } + picked
        }
        val nextCatalog = if (alreadyInCatalog) {
            catalog
        } else {
            catalog.copy(
                projects = catalog.projects + picked,
                machineIds = if (picked.machineId.isNotEmpty() && picked.machineId !in catalog.machineIds) {
                    catalog.machineIds + picked.machineId
                } else {
                    catalog.machineIds
                },
            )
        }
        val nextTarget = CreateSessionModel.select(nextCatalog, target, picked.id)
        targetChosen = true
        target = nextTarget
        updatePrefs { prefs -> CreateSessionModel.withTarget(prefs, nextTarget) }
    }

    Box(Modifier.fillMaxSize()) {
    Scaffold(
        contentWindowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout),
        containerColor = colors.bgBase,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                title = { Text(titleOverride ?: stringResource(R.string.create_title), style = LodyTheme.typography.headline, color = colors.textPrimary) },
                navigationIcon = {
                    val back = stringResource(R.string.chat_back)
                    IconButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = back }) {
                        Icon(LodyIcons.Back, contentDescription = null, tint = colors.iconPrimary, modifier = Modifier.size(LodyIconSize.md))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.bgBase, scrolledContainerColor = colors.bgBase),
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding)
                .imePadding()
                .pointerInput(dismissKeyboard) { detectTapGestures(onTap = { dismissKeyboard(); openContext = null }) },
        ) {
            headerContent?.invoke()
            val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
            val machineOverview = CreateMachineOverviewModel.build(
                machineId = target.machineId,
                machineName = target.machineId?.let { catalog.machineNames[it] }.orEmpty(),
                os = target.machineId?.let { catalog.machineOs[it] },
                presence = machinePresence,
                onlineMachineIdsFallback = onlineMachines,
                agentUsage = target.machineId?.let { snapshot?.agentUsage?.get(it) },
                activeAgentConfigId = agent?.id,
            )
            // Bottom-aligned above the composer; an expanded list grows upward and, once the
            // panel outgrows the space, scrolls (anchored at its bottom). When resting with
            // enough room, the upper canvas shows the selected computer's telemetry and quotas.
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val showPrompts = starterPrompts && field.text.isEmpty() && attachments.isEmpty() && !attempted &&
                    openContext == null && maxHeight >= STARTER_PROMPTS_ROOM
                // Starter prompts take its place on the first session.
                val showOverview = !starterPrompts && openContext == null &&
                    !imeVisible &&
                    machineOverview != null &&
                    maxHeight >= machineOverview.minimumHeightDp + 168.dp
                Column(Modifier.fillMaxSize()) {
                    if (showOverview && machineOverview != null) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(horizontal = LodyLayout.screenPaddingX),
                            contentAlignment = Alignment.Center,
                        ) {
                            CreateMachineOverview(
                                overview = machineOverview,
                                onInspectQuota = { item ->
                                    dismissKeyboard()
                                    if (!attempted) inspectedQuota = item
                                },
                            )
                        }
                    }
                    Box(
                        modifier = if (showOverview) Modifier.fillMaxWidth() else Modifier.weight(1f).fillMaxWidth(),
                        contentAlignment = Alignment.BottomStart,
                    ) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState(), reverseScrolling = true)
                                .padding(horizontal = LodyLayout.screenPaddingX),
                            verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                        ) {
                            if (showPrompts) FirstRunPrompts(
                                hasProject = !target.chat && target.projectId != null,
                                onPick = { userEditedPrompt = true; prompt = it; composerFocusRequester.requestFocus() },
                                Modifier.padding(bottom = LodySpacing.md),
                            )
                            ContextPanel(catalog, target, onSearchFocus = { searchFocused = it }, open = openContext, onOpenChange = { openContext = it },
                                availableMachines = options?.agents?.map { it.machineId }?.toSet().takeIf { onlineMachines != null },
                                onlineMachines = onlineMachines,
                                cloudInfoMap = cloudInfoMap,
                                onMoreProjects = { if (!attempted) projectPickerOpen = true },
                                onAddLocalProject = if (projectAdding != null || runCatching { application.projectAdding }.getOrNull() != null) {
                                    {
                                        if (!attempted) {
                                            dismissKeyboard()
                                            openContext = null
                                            browseFolderOpen = true
                                        }
                                    }
                                } else null,
                                onChange = { next ->
                                    if (!attempted) {
                                        targetChosen = true
                                        target = next
                                        updatePrefs { prefs -> CreateSessionModel.withTarget(prefs, next) }
                                    }
                                })
                            if (github || (branchVisible && branches.page?.git != false)) {
                                val localWord = stringResource(R.string.create_branch_local)
                                val remoteWord = stringResource(R.string.create_branch_remote)
                                BranchLine(branches, branchLoading, branchFailed,
                                    enabled = !attempted && (github || localWorktree),
                                    inactive = !github && !localWorktree,
                                    label = { name -> if (github) name else CreateSessionModel.branchLabel(name, localWord, remoteWord) },
                                    emptyText = stringResource(R.string.create_no_branches),
                                    onSearchFocus = { searchFocused = it }, open = openContext == "branch", onOpenChange = { openContext = if (it) "branch" else null },
                                    onChange = { name ->
                                        branches = branches.select(name)
                                        val key = branchKey ?: branchRepo
                                        scope.launch {
                                            try { repository.selectBranch(runtimeScope, key, name) }
                                            catch (cancelled: CancellationException) { throw cancelled }
                                            catch (_: Exception) { }
                                        }
                                    },
                                    onMore = {
                                        if (!branchLoading) {
                                            if (!branchFailed && branches.page?.hasMore == true) {
                                                if (github) branchPage = branches.page?.nextPage ?: 1
                                                else { localCursor = branches.page?.nextCursor; branchPage++ }
                                            }
                                            branchAttempt++
                                        }
                                    })
                            }
                            // The worktree switch stays directly above the composer; the base-branch line
                            // it reveals sits above it, as web's pill order.
                            if (localProject) {
                                WorktreeChip(target.worktree) {
                                    dismissKeyboard()
                                    if (!attempted) { targetChosen = true; target = target.copy(worktree = it) }
                                }
                            }
                        }
                    }
                }
            }
            val displayModelId = capability?.selectedModelId(modelId, optionValues)?.withoutDefaultSentinel()
            val modelName = capability?.models?.firstOrNull { it.id == displayModelId }?.name ?: displayModelId
            val runConfigLabels = rememberRunConfigLabels()
            val displayEffort = capability?.resolvedEffort(modelId, effort, optionValues)?.let { capability.effortLabel(it, runConfigLabels) }
                ?: effort?.withoutDefaultSentinel()?.let { capability?.effortLabel(it, runConfigLabels) ?: runConfigLabels.effort(it) }
            val displayModeId = permission?.value ?: modeId
            val modeName = (permission?.options?.firstOrNull { it.id == permission.value } ?: capability?.modes?.firstOrNull { it.id == modeId })
                ?.let { runConfigLabels.mode(capability, it.id, it.name) }
            val selectedCloudInfo = target.machineId?.let { cloudInfoMap[it] }
            val wakeFailedFallback = stringResource(R.string.cloud_machines_compute_wake_failed)
            if (!coverComposer && selectedCloudInfo != null && selectedCloudInfo.displayState != CloudMachineDisplayState.AWAKE) {
                CloudMachineComposerStrip(
                    info = selectedCloudInfo,
                    wakeBusy = cloudWakeBusy,
                    onWake = {
                        val machineId = selectedCloudInfo.machineId
                        cloudWakeBusy = true
                        scope.launch {
                            try {
                                cloudRepo?.wakeManually(runtimeScope, machineId)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Throwable) {
                                snackbar.showSnackbar(
                                    CloudMachineFormatting.mapOperationError(error, resources, wakeFailedFallback),
                                )
                            } finally {
                                cloudWakeBusy = false
                            }
                        }
                    },
                    modifier = Modifier.padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.xs),
                )
            }
            // Keep composer state mounted, but place it under the IME during picker search.
            Box(
                Modifier
                    .graphicsLayer { alpha = if (coverComposer) 0f else 1f }
                    .layout { measurable, constraints ->
                        val child = measurable.measure(constraints)
                        layout(child.width, if (coverComposer) 0 else child.height) { child.placeRelative(0, 0) }
                    }
                    .dismissOnPreImeBack(enabled = attachMenu) { attachMenu = false },
            ) {
                val composerMcpState = mcpCatalog?.takeIf { it.servers.isNotEmpty() }?.let { catalog ->
                    ComposerMcpState(
                        servers = catalog.servers,
                        selectedIds = selectedMcpIds,
                        existingSession = false,
                        disabled = attempted || busy,
                    )
                }
                ComposerAddMenu(
                    expanded = attachMenu,
                    onDismiss = { attachMenu = false },
                    onPickPhotos = {
                        photoPicker.launch(androidx.activity.result.PickVisualMediaRequest(androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                    },
                    onPickFiles = { filePicker.launch(arrayOf("*/*")) },
                    mcp = composerMcpState,
                    onToggleMcpServer = { serverId ->
                        if (!attempted && !busy) {
                            mcpOverride = SessionMcpSelection.toggled(selectedMcpIds, serverId)
                        }
                    },
                )
                Composer(
                    field,
                    onPromptChange = { if (!attempted && it.text.length <= 32000) { if (it.text != field.text) userEditedPrompt = true; field = app.lody.android.chat.MentionPresentation.edit(field, it); prompt = field.text } },
                    onFocusChange = { composerFocused = it },
                    focusRequester = composerFocusRequester,
                referencePresentation = mentions.presentation(LodyTheme.colors.accentOnSubtle, LodyTheme.colors.accentSubtle),
                    attachments = attachments,
                    onRemoveAttachment = { id ->
                        if (!busy) {
                            val dropped = attachments.filter { it.id == id }
                            attachmentImports?.let { dir -> scope.launch(kotlinx.coroutines.Dispatchers.IO) { SessionAttachmentUploads.discard(dropped, dir) } }
                            attachments = attachments.filterNot { it.id == id }
                        }
                    },
                    busy = busy || importingShare,
                    onAttach = { if (!busy) attachMenu = true },
                    onRunConfig = { dismissKeyboard(); if (!attempted) runConfig = true },
                    onSend = send,
                    enabled = canSend,
                    agentReady = agent != null,
                    agentCliType = agent?.cliType,
                    agentType = agent?.agentType,
                    roleEmoji = activeRole?.role?.emoji,
                    roleName = activeRole?.role?.name,
                    agentName = agent?.name,
                    face = listOfNotNull(modelName ?: agent?.name, displayEffort),
                    mode = displayModeId,
                    modeLabel = modeName,
                    waiting = waitingText,
                    // Web's landing usage: the selected agent's subscription windows for this model.
                    usage = agent?.let { selected ->
                        snapshot?.agentUsage?.get(selected.machineId)?.forSelection(selected.id, selected.agentType, modelId)
                    }?.let { app.lody.android.runtime.SessionUsage(quota = it, modelId = modelId) },
                )
            }
            // @ references, docked between the prompt and the keyboard as in a conversation; they
            // come from the chosen project, computer and agent (iOS creation `MentionSource`).
            val mentionSource = MentionSource(
                projectId = target.projectId.takeUnless { target.chat }, machineId = target.machineId,
                agentConfigId = agent?.id, cliType = agent?.cliType, agentType = agent?.agentType,
            )
            LaunchedEffect(runtimeScope, mentionSource) {
                if (mentionSource.machineId == null) return@LaunchedEffect
                mentions.load(runtimeScope) { category -> repository.mentions(runtimeScope, category, mentionSource) }
            }
            app.lody.android.chat.MentionDock(
                mentions, field, active = composerFocused && !attempted && !coverComposer,
                loadShortcut = { shortcutId -> repository.shortcut(runtimeScope, shortcutId) },
            ) { next -> if (!attempted) { field = next; prompt = next.text } }
        }
    }
    val pickerProjects = CreateSessionModel.projects(catalog).filter { CreateSessionModel.isUsable(it, target) }
    val pickerMachineName = CreateSessionModel.machines(catalog, onlineMachines)
        .firstOrNull { it.first == target.machineId }?.second
    val folderService = projectAdding ?: runCatching { application.projectAdding }.getOrNull()
    AnimatedVisibility(
        visible = projectPickerOpen,
        enter = slideInHorizontally(tween(app.lody.android.designsystem.LodyMotion.slowMillis)) { it },
        exit = slideOutHorizontally(tween(app.lody.android.designsystem.LodyMotion.slowMillis)) { it },
    ) {
        CreateProjectPickerScreen(
            projects = pickerProjects,
            machineNames = catalog.machineNames,
            selectedProjectId = target.projectId.takeUnless { target.chat },
            machineName = pickerMachineName,
            loadRepositories = { repository.repositories(runtimeScope) },
            onBrowse = folderService?.let { { browseFolderOpen = true } },
            onPick = { picked ->
                projectPickerOpen = false
                applyPickedProject(picked)
            },
            onBack = { projectPickerOpen = false },
        )
    }
    if (browseFolderOpen && folderService != null) {
        val alreadyAddedText = stringResource(R.string.projects_local_already_added)
        app.lody.android.home.LocalFolderSheet(
            service = folderService,
            scope = runtimeScope,
            initialMachineId = target.machineId,
            onDismiss = { browseFolderOpen = false },
            onAdded = { added ->
                browseFolderOpen = false
                projectPickerOpen = false
                applyPickedProject(added.project)
                if (added.alreadyRegistered) {
                    scope.launch { snackbar.showSnackbar(alreadyAddedText) }
                }
            },
        )
    }
    }
    inspectedQuota?.let { item ->
        CreateQuotaDetailSheet(
            item = item,
            onDismiss = { inspectedQuota = null },
        )
    }
    if (runConfig) {
        ModalBottomSheet(
            onDismissRequest = { runConfig = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = colors.bgBase,
        ) {
            if (agents.isEmpty()) {
                Text(
                    stringResource(if (optionsFresh) R.string.create_no_available_agents else R.string.create_waiting_agents),
                    style = LodyTheme.typography.body,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(LodyLayout.screenPaddingX),
                )
            }
            fun saveMachineSelection(
                nextAgentId: String?,
                nextModelId: String?,
                nextModeId: String?,
                nextEffort: String?,
                nextPermissionOptionId: String?,
                nextPermissionOptionValue: String?,
                nextRoleId: String?,
            ) {
                val machine = target.machineId ?: return
                val resolvedAgentId = nextAgentId ?: agent?.id ?: return
                updatePrefs { prefs ->
                    CreateSessionModel.withMachineSelection(
                        prefs,
                        machine,
                        RunSelection(
                            agentId = resolvedAgentId,
                            modelId = nextModelId,
                            modeId = nextModeId,
                            effort = nextEffort,
                            permissionOptionId = nextPermissionOptionId,
                            permissionOptionValue = nextPermissionOptionValue,
                            agentRoleId = nextRoleId,
                        ),
                    )
                }
            }
            val pickRole: (String) -> Unit = { id ->
                roleItems.firstOrNull { it.role.id == id && it.unavailable == null }?.let { item ->
                    val roleCap = options?.capability(agents.firstOrNull { it.id == item.target.agentConfigId })
                    val choice = CreateSessionModel.roleChoice(item.target, roleCap?.reasoningEffortConfigId)
                    runConfigUserEdited = true
                    agentId = item.target.agentConfigId; modelId = choice.modelId; modeId = choice.modeId; effort = choice.effort
                    roleId = item.role.id; planPick = null; fastPick = null; extraOptionPicks = emptyMap(); permissionOptionId = null; permissionOptionValue = null
                    saveMachineSelection(item.target.agentConfigId, choice.modelId, choice.modeId, choice.effort, null, null, item.role.id)
                }
            }
            val currentKey = agent?.let {
                CreateSessionModel.recentKey(
                    it.machineId,
                    RunSelection(it.id, modelId, modeId, effort, permissionOptionId, permissionOptionValue),
                    activeRole?.role?.id,
                )
            }
            val recents = CreateSessionModel.recentItems(runPrefs?.recents.orEmpty(), target.machineId, agents, roleItems, currentKey)
            val runConfigLabels = rememberRunConfigLabels()
            val selectedModelId = capability?.selectedModelId(modelId, optionValues) ?: modelId
            val selectedEffortId = capability?.selectedEffort(modelId, effort, optionValues) ?: effort
            val selectedModeId = permission?.value ?: modeId
            ComposerRunConfigSheet(
                // Web's "Recently used": whole configurations, read like the chip; a pick applies all of it.
                recents = recents.mapNotNull { record ->
                    val recentAgent = agents.firstOrNull { it.id == record.selection.agentId } ?: return@mapNotNull null
                    val recentCapability = options?.capability(recentAgent)
                    val role = record.agentRoleId?.let { id -> roleItems.firstOrNull { it.role.id == id } }
                    val selection = record.selection
                    val recentModeLabel = selection.permissionOptionValue?.let { value ->
                        val opt = when (selection.permissionOptionId) {
                            recentCapability?.permissionOption?.id -> recentCapability?.permissionOption
                            recentCapability?.modeOption?.id -> recentCapability?.modeOption
                            else -> null
                        }
                        runConfigLabels.mode(recentCapability, value, opt?.options?.firstOrNull { it.id == value }?.name ?: value)
                    } ?: selection.modeId?.let { id -> runConfigLabels.mode(recentCapability, id, recentCapability?.modes?.firstOrNull { it.id == id }?.name ?: id) }
                    PickerOption(
                        CreateSessionModel.recentKey(record), role?.role?.name ?: recentAgent.name, selected = false,
                        subtitle = listOfNotNull(
                            selection.modelId?.let { id -> recentCapability?.models?.firstOrNull { it.id == id }?.name ?: id },
                            selection.effort?.let { recentCapability?.effortLabel(it, runConfigLabels) ?: runConfigLabels.effort(it) },
                            recentModeLabel,
                        ).joinToString(" · "),
                        agent = (recentAgent.cliType to recentAgent.agentType).takeIf { role == null },
                        emoji = role?.role?.emoji,
                    )
                },
                onRecent = { key ->
                    recents.firstOrNull { CreateSessionModel.recentKey(it) == key }?.let { record ->
                        // Recorded as a Role: re-apply the Role, whose instruction rides with it.
                        val recordedRole = record.agentRoleId
                        if (recordedRole != null) pickRole(recordedRole)
                        else {
                            val recentAgent = agents.firstOrNull { it.id == record.selection.agentId }
                            if (recentAgent != null) {
                                val applied = CreateSessionModel.applicable(record.selection, options?.capability(recentAgent))
                                runConfigUserEdited = true
                                agentId = applied.agentId; modelId = applied.modelId; modeId = applied.modeId; effort = applied.effort
                                permissionOptionId = applied.permissionOptionId; permissionOptionValue = applied.permissionOptionValue
                                roleId = null; planPick = null; fastPick = null; extraOptionPicks = emptyMap()
                                saveMachineSelection(applied.agentId, applied.modelId, applied.modeId, applied.effort, applied.permissionOptionId, applied.permissionOptionValue, null)
                            }
                        }
                    }
                    runConfig = false
                },
                agentRefresh = agent?.takeIf { machineOnline && refreshableAgents?.contains(it.id) == true }?.let { selected ->
                    val running = agentRefresh.running?.id == selected.id
                    val outcome = agentRefresh.outcome?.takeIf { it.agentId == selected.id }
                    RunConfigFooter(
                        title = stringResource(R.string.create_agent_refresh, selected.name),
                        // Another agent's refresh also blocks this one; the runtime reads one at a time.
                        running = agentRefresh.running != null,
                        status = when {
                            running -> app.lody.android.home.refreshLine(agentRefresh.progress)
                            agentRefresh.running != null -> stringResource(R.string.settings_agent_refreshing)
                            outcome is CreationAgentRefresh.Outcome.Done -> stringResource(R.string.settings_agent_refresh_done)
                            outcome is CreationAgentRefresh.Outcome.AuthRequired -> stringResource(R.string.settings_agent_auth_required)
                            outcome is CreationAgentRefresh.Outcome.Failed -> app.lody.android.home.providerError(outcome.code)
                            else -> null
                        },
                        statusIsError = outcome is CreationAgentRefresh.Outcome.AuthRequired || outcome is CreationAgentRefresh.Outcome.Failed,
                    )
                },
                showRole = roles != null && agents.isNotEmpty(),
                roleItems = roleItems,
                activeRoleId = activeRole?.role?.id,
                agentOptions = agents.map { PickerOption(it.id, it.name, it.id == agent?.id, agent = it.cliType to it.agentType) },
                agentLocked = false,
                capability = capability,
                modelId = selectedModelId,
                modelLabel = null,
                effortId = selectedEffortId,
                efforts = capability?.effortsFor(modelId, optionValues).orEmpty(),
                modeId = selectedModeId,
                modeOptions = permission?.options ?: capability?.modes.orEmpty(),
                extraSelectValues = capability?.extraSelectOptions.orEmpty().associate { option ->
                    option.id to capability?.selectOptionValue(option, optionValues)
                },
                planOn = capability?.planOn(optionValues),
                fastOn = capability?.fastOn(optionValues, modelId),
                extraBooleans = capability?.extraBooleanSwitches.orEmpty().associate { option ->
                    option.id to (capability?.switchOn(option, optionValues) == true)
                },
            ) { action ->
                when (action) {
                    // None clears the name, not the values it seeded; picking a Role sets its
                    // agent and exactly what it pins.
                    is ComposerRunConfigAction.PickRole -> if (action.roleId == null) {
                        runConfigUserEdited = true
                        roleId = null
                        saveMachineSelection(agent?.id, modelId, modeId, effort, permissionOptionId, permissionOptionValue, null)
                    } else pickRole(action.roleId)
                    is ComposerRunConfigAction.PickAgent -> {
                        runConfigUserEdited = true
                        agentId = action.agentId; modelId = null; modeId = null; effort = null; roleId = null; permissionOptionId = null; permissionOptionValue = null; extraOptionPicks = emptyMap()
                        saveMachineSelection(action.agentId, null, null, null, null, null, null)
                    }
                    is ComposerRunConfigAction.PickModel -> {
                        runConfigUserEdited = true
                        val effectiveAgentId = agentId ?: agent?.id
                        val nextEffort = effort?.takeIf { current -> capability?.effortsFor(action.modelId, optionValues)?.contains(current) == true }
                        agentId = effectiveAgentId; modelId = action.modelId; effort = nextEffort
                        val nextRoleId = roleCandidate?.takeIf { CreateSessionModel.roleApplied(it, effectiveAgentId, action.modelId, modeId, nextEffort, optionValues, capability?.reasoningEffortConfigId) }?.role?.id
                        saveMachineSelection(effectiveAgentId, action.modelId, modeId, nextEffort, permissionOptionId, permissionOptionValue, nextRoleId)
                    }
                    is ComposerRunConfigAction.PickEffort -> {
                        runConfigUserEdited = true
                        val effectiveAgentId = agentId ?: agent?.id
                        agentId = effectiveAgentId; effort = action.effort
                        val nextRoleId = roleCandidate?.takeIf { CreateSessionModel.roleApplied(it, effectiveAgentId, modelId, modeId, action.effort, optionValues, capability?.reasoningEffortConfigId) }?.role?.id
                        saveMachineSelection(effectiveAgentId, modelId, modeId, action.effort, permissionOptionId, permissionOptionValue, nextRoleId)
                    }
                    is ComposerRunConfigAction.PickMode -> {
                        runConfigUserEdited = true
                        val effectiveAgentId = agentId ?: agent?.id
                        agentId = effectiveAgentId
                        val nextModeId = if (permission?.configId != null) modeId else action.modeId
                        val nextPermId = if (permission?.configId != null) permission.configId else permissionOptionId
                        val nextPermVal = if (permission?.configId != null) action.modeId else permissionOptionValue
                        modeId = nextModeId; permissionOptionId = nextPermId; permissionOptionValue = nextPermVal
                        val nextPermPick = if (nextPermId != null && nextPermVal != null) nextPermId to nextPermVal else null
                        val nextOptions = CreateSessionModel.optionValues(
                            capability,
                            roleCandidate?.let { CreateSessionModel.roleChoice(it.target, capability?.reasoningEffortConfigId).options }.orEmpty(),
                            modelId, planPick, fastPick, nextPermPick, extraOptionPicks,
                        )
                        val nextRoleId = roleCandidate?.takeIf { CreateSessionModel.roleApplied(it, effectiveAgentId, modelId, nextModeId, effort, nextOptions, capability?.reasoningEffortConfigId) }?.role?.id
                        saveMachineSelection(effectiveAgentId, modelId, nextModeId, effort, nextPermId, nextPermVal, nextRoleId)
                    }
                    is ComposerRunConfigAction.TogglePlan -> { runConfigUserEdited = true; planPick = action.on }
                    is ComposerRunConfigAction.ToggleFast -> { runConfigUserEdited = true; fastPick = action.on }
                    is ComposerRunConfigAction.PickOption -> {
                        runConfigUserEdited = true
                        extraOptionPicks = extraOptionPicks + (action.optionId to action.value)
                    }
                    is ComposerRunConfigAction.ToggleOption -> {
                        runConfigUserEdited = true
                        extraOptionPicks = extraOptionPicks + (action.optionId to action.on)
                    }
                    ComposerRunConfigAction.RefreshAgent -> agent?.let { selected ->
                        // The page's scope: closing the sheet does not cancel a refresh that the machine finishes anyway.
                        cloudRepo?.ensureAwakeForExplicitAction(runtimeScope, selected.machineId)
                        scope.launch { agentRefresh.refresh(selected)?.let { fresh -> options = fresh } }
                    }
                }
            }
        }
    }
}


@Composable
private fun ContextPanel(
    catalog: CatalogSnapshot,
    target: CreateTarget,
    onSearchFocus: (Boolean) -> Unit,
    open: String?,
    onOpenChange: (String?) -> Unit,
    onlineMachines: Set<String>?,
    availableMachines: Set<String>?,
    cloudInfoMap: Map<String, CloudMachineDisplayInfo> = emptyMap(),
    onMoreProjects: () -> Unit,
    onAddLocalProject: (() -> Unit)? = null,
    onChange: (CreateTarget) -> Unit,
) {
    // One list open at a time, as web's picker coordinator.
    val dismissKeyboard = rememberKeyboardDismissal()
    val toggle = { id: String -> dismissKeyboard(); onOpenChange(if (open == id) null else id) }

    val machines = CreateSessionModel.machines(catalog, onlineMachines)
    val machineName = machines.firstOrNull { it.first == target.machineId }?.second
    val unavailableMachine = stringResource(R.string.create_machine_no_agents)
    val offlineMachine = stringResource(R.string.home_offline)
    val selectedCloudInfo = target.machineId?.let { cloudInfoMap[it] }
    PickerCard(
        onSearchFocus = onSearchFocus,
        icon = if (selectedCloudInfo != null) LodyIcons.Cloud else machineIcon(catalog, target.machineId),
        title = machineName ?: stringResource(R.string.create_pick_machine),
        placeholder = machineName == null,
        options = if (CreateSessionModel.machineChoosable(catalog)) machines.map { (id, name) ->
            val cloudInfo = cloudInfoMap[id]
            val cloudSubtitle = cloudInfo?.let {
                "${stringResource(CloudMachineFormatting.shapeCompactLabelRes(it.shape))} · ${stringResource(CloudMachineFormatting.displayStateShortLabelRes(it.displayState))}"
            }
            val offline = onlineMachines != null && id !in onlineMachines && cloudInfo?.isReadyForNewChat != true
            val unavailable = availableMachines != null && id !in availableMachines && cloudInfo?.isReadyForNewChat != true
            PickerOption(
                id = id,
                title = name,
                selected = id == target.machineId,
                icon = if (cloudInfo != null) LodyIcons.Cloud else machineIcon(catalog, id),
                subtitle = cloudSubtitle ?: if (offline) offlineMachine else if (unavailable) unavailableMachine else "",
                disabled = if (cloudInfo != null) !cloudInfo.isReadyForNewChat else (offline || unavailable),
            )
        } else emptyList(),
        open = open == MACHINE,
        onToggle = { toggle(MACHINE) },
        onPick = { onOpenChange(null); onChange(CreateSessionModel.pickMachine(catalog, target, it)) },
        searchPlaceholder = stringResource(R.string.create_search_machines),
        nestedOptions = true,
    )

    val projects = CreateSessionModel.projects(catalog)
    val project = projects.firstOrNull { it.id == target.projectId }
    val chatLabel = stringResource(R.string.create_chat_only)
    val chatOption = PickerOption(CHAT, chatLabel, selected = target.chat, icon = LodyIcons.Close)
    val addProjectOption = onAddLocalProject?.let {
        PickerOption(ADD_PROJECT, stringResource(R.string.create_add_project), selected = false, icon = LodyIcons.FolderPlus)
    }
    val usable = projects.filter { CreateSessionModel.isUsable(it, target) }
    PickerCard(
        onSearchFocus = onSearchFocus,
        icon = when {
            target.chat -> LodyIcons.Close
            CreateSessionModel.isGithub(project?.id) -> LodyIcons.Github
            CreateSessionModel.isGroup(project?.id) -> LodyIcons.ProjectGroup
            else -> LodyIcons.Folder
        },
        title = if (target.chat) chatLabel else project?.name ?: stringResource(R.string.create_pick_project),
        placeholder = !target.chat && project == null,
        // No project, the five most recent, More projects…, then Add a folder; search covers every project.
        options = listOf(chatOption) + CreateSessionModel.recent(catalog, target).map { it.option(target) } +
            PickerOption(MORE, stringResource(R.string.create_more_projects), selected = false, icon = LodyIcons.More) +
            listOfNotNull(addProjectOption),
        searchOptions = listOf(chatOption) + usable.map { it.option(target) } + listOfNotNull(addProjectOption),
        searchPlaceholder = stringResource(R.string.create_search_projects),
        scopeLabel = machineName.orEmpty(),
        repository = project?.repoFullName ?: project?.id?.removePrefix("github:")?.takeIf { CreateSessionModel.isGithub(project.id) },
        open = open == PROJECT,
        onToggle = { toggle(PROJECT) },
        onPick = { id ->
            when (id) {
                MORE -> { onOpenChange(null); onMoreProjects() }
                ADD_PROJECT -> { onOpenChange(null); onAddLocalProject?.invoke() }
                CHAT -> { onOpenChange(null); onChange(CreateSessionModel.chat(catalog, target)) }
                else -> { onOpenChange(null); onChange(CreateSessionModel.select(catalog, target, id)) }
            }
        },
        nestedOptions = true,
    )
}

/** iOS draws SF Symbols by OS; Android uses the matching Lucide marks. */
internal fun machineIcon(kind: CreateSessionModel.MachineKind): ImageVector = when (kind) {
    CreateSessionModel.MachineKind.Laptop -> LodyIcons.Machine
    CreateSessionModel.MachineKind.Desktop -> LodyIcons.Desktop
    CreateSessionModel.MachineKind.Server -> LodyIcons.Server
}

private fun machineIcon(catalog: CatalogSnapshot, id: String?): ImageVector =
    machineIcon(CreateSessionModel.machineKind(catalog, id))

private const val MACHINE = "machine"
private const val PROJECT = "project"
private const val CHAT = "chat"
private const val MORE = "more"
private const val ADD_PROJECT = "add-project"

private fun CatalogProject.option(target: CreateTarget) = PickerOption(
    repository = repoFullName ?: id.removePrefix("github:").takeIf { CreateSessionModel.isGithub(id) },
    id = id,
    title = name,
    selected = !target.chat && id == target.projectId,
    // A group's row carries "N repositories" (put in its rootPath when the groups are listed).
    subtitle = if (CreateSessionModel.isGithub(id)) "GitHub" else rootPath.replace(Regex("^/(Users|home)/[^/]+"), "~"),
    icon = when {
        CreateSessionModel.isGithub(id) -> LodyIcons.Github
        CreateSessionModel.isGroup(id) -> LodyIcons.ProjectGroup
        else -> LodyIcons.Folder
    },
)

/** Web's worktree chip as iOS draws it: a checkbox and the word, no fill. */
@Composable
private fun WorktreeChip(on: Boolean, onChange: (Boolean) -> Unit) {
    val colors = LodyTheme.colors
    Row(
        modifier = Modifier
            .heightIn(min = LodySize.controlMd)
            .clip(RoundedCornerShape(LodyRadius.md))
            .toggleable(value = on, role = Role.Checkbox, onValueChange = onChange)
            .padding(horizontal = LodySpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalMinimumInteractiveComponentSize provides 0.dp) {
            androidx.compose.material3.Checkbox(
                checked = on, onCheckedChange = null,
                modifier = Modifier.size(LodyIconSize.md),
                colors = androidx.compose.material3.CheckboxDefaults.colors(
                    checkedColor = colors.accentSolid, uncheckedColor = colors.borderDefault,
                    checkmarkColor = colors.textOnAccent,
                ),
            )
        }
        Text(stringResource(R.string.create_worktree), style = LodyTheme.typography.subhead, color = colors.textSecondary)
    }
}

/** Cached choices stay interactive while the next snapshot loads. */
@Composable
private fun BranchLine(
    state: BranchState, loading: Boolean, failed: Boolean, enabled: Boolean,
    inactive: Boolean = false,
    label: (String) -> String = { it }, emptyText: String = "",
    onSearchFocus: (Boolean) -> Unit, open: Boolean, onOpenChange: (Boolean) -> Unit, onChange: (String) -> Unit, onMore: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val dismissKeyboard = rememberKeyboardDismissal()
    val colors = LodyTheme.colors
    val trimmed = query.trim()
    val choices = state.choices.filter {
        trimmed.isEmpty() || it.contains(trimmed, ignoreCase = true) || label(it).contains(trimmed, ignoreCase = true)
    }
    Column {
        Row(Modifier.fillMaxWidth().heightIn(min = LodySize.controlMd).clickable(enabled = enabled) { dismissKeyboard(); onOpenChange(!open) }
            .padding(horizontal = LodySpacing.xs), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
            Icon(LodyIcons.Branch, null, tint = if (inactive) colors.iconTertiary else colors.iconSecondary, modifier = Modifier.size(LodyIconSize.md))
            Text(label(state.selected).ifEmpty { stringResource(R.string.create_branch_name) }, style = LodyTheme.typography.body,
                color = when {
                    inactive -> colors.textTertiary
                    state.selected.isEmpty() -> colors.textPlaceholder
                    else -> colors.textPrimary
                }, modifier = Modifier.weight(1f))
            // 24dp matches the stacked popup chevrons it replaces.
            if (loading && state.page == null) app.lody.android.designsystem.LodyLoadingIndicator(Modifier.size(LodyIconSize.lg))
            else PopupIndicator()
        }
        if (open) {
            Row(Modifier.fillMaxWidth().heightIn(min = LodySize.controlMd).padding(horizontal = LodySpacing.xs),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
                Icon(LodyIcons.Search, contentDescription = null, tint = colors.iconTertiary, modifier = Modifier.size(LodyIconSize.md))
                BasicTextField(value = query, onValueChange = { query = it }, singleLine = true,
                    textStyle = LodyTheme.typography.callout.copy(color = colors.textPrimary),
                    modifier = Modifier.weight(1f).onFocusChanged { onSearchFocus(it.isFocused) },
                    decorationBox = { field -> Box { if (query.isEmpty()) Text(stringResource(R.string.create_search_branches), style = LodyTheme.typography.callout, color = colors.textPlaceholder); field() } })
            }
            LazyColumn(Modifier.heightIn(max = LodySize.listRow * 6)) {
              items(choices, key = { it }) { name ->
                val chosen = name == state.selected
                Row(Modifier.fillMaxWidth().padding(horizontal = LodySpacing.sm).heightIn(min = LodySize.listRow)
                    .clip(RoundedCornerShape(LodyRadius.md))
                    .background(if (chosen) colors.accentSubtle else Color.Transparent)
                    .clickable(enabled = enabled) { dismissKeyboard(); onChange(name); onOpenChange(false) }
                    // A branch has no leading mark, so its text aligns with the line's title.
                    .padding(start = LodySpacing.xs + LodyIconSize.md + LodySpacing.md - LodySpacing.sm, end = LodySpacing.sm, top = LodySpacing.xs, bottom = LodySpacing.xs),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(label(name), style = LodyTheme.typography.callout,
                        color = if (chosen) colors.textPrimary else colors.textSecondary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    if (chosen) Icon(LodyIcons.Check, null, tint = colors.accentFg, modifier = Modifier.size(LodyIconSize.sm))
                }
              }
            }
            // A filtered list with no matches gets its own hint; an actually empty list keeps the
            // "no branches" copy. Both sit on the line's title and branch rows.
            val emptyLabel = when {
                state.page == null || loading || failed -> null
                state.choices.isEmpty() -> emptyText
                trimmed.isNotEmpty() && choices.isEmpty() -> stringResource(R.string.create_branches_search_empty, trimmed)
                else -> null
            }
            if (emptyLabel != null) {
                Text(emptyLabel, style = LodyTheme.typography.callout, color = colors.textPlaceholder,
                    modifier = Modifier.padding(start = LodySpacing.xs + LodyIconSize.md + LodySpacing.md, top = LodySpacing.sm, end = LodySpacing.sm, bottom = LodySpacing.sm))
            }
            if (failed || state.page?.hasMore == true || (loading && state.page == null)) {
                // The footer action shares the list's text line instead of the button's own gutter.
                TextButton(
                    onClick = { dismissKeyboard(); onMore() },
                    enabled = enabled && !loading,
                    contentPadding = PaddingValues(
                        start = LodySpacing.xs + LodyIconSize.md + LodySpacing.md,
                        top = LodySpacing.sm, end = LodySpacing.sm, bottom = LodySpacing.sm,
                    ),
                ) {
                    // Matches the branch line's own loader, so a retry does not shrink it.
                    if (loading) app.lody.android.designsystem.LodyLoadingIndicator(Modifier.size(LodyIconSize.lg))
                    else Text(stringResource(if (failed) R.string.chat_retry else R.string.create_more_branches))
                }
            }
        }
    }
}


/**
 * Web's mobile composer on a floating surface (Android has no Liquid Glass; the Home tab bar's
 * overlay + shadow stands in): prompt, then + and the run-config chip leading, send trailing.
 * No @ button, as web and iOS. One line at rest; three while editing.
 */
@Composable
internal fun Composer(
    prompt: androidx.compose.ui.text.input.TextFieldValue,
    onPromptChange: (androidx.compose.ui.text.input.TextFieldValue) -> Unit,
    onFocusChange: (Boolean) -> Unit,
    focusRequester: androidx.compose.ui.focus.FocusRequester = remember { androidx.compose.ui.focus.FocusRequester() },
    referencePresentation: androidx.compose.ui.text.input.VisualTransformation = androidx.compose.ui.text.input.VisualTransformation.None,
    attachments: List<PendingAttachment>,
    onRemoveAttachment: (String) -> Unit,
    busy: Boolean,
    onAttach: () -> Unit,
    onRunConfig: () -> Unit,
    onSend: () -> Unit,
    enabled: Boolean,
    agentReady: Boolean,
    agentCliType: String?,
    agentType: String?,
    roleEmoji: String?,
    roleName: String?,
    agentName: String?,
    face: List<String>,
    mode: String?,
    modeLabel: String?,
    waiting: String,
    usage: app.lody.android.runtime.SessionUsage? = null,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val shape = RoundedCornerShape(LodyRadius.xl)
    // Web's landing prompt: "Work with <assistant>" once one is chosen — the Agent Role when one is.
    val workWith = roleName ?: agentName
    val placeholder = if (workWith.isNullOrEmpty()) stringResource(R.string.create_composer_placeholder)
        else stringResource(R.string.create_composer_placeholder_agent, workWith)
    var focused by remember { mutableStateOf(false) }
    Column(
        Modifier
            .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.sm)
            .fillMaxWidth()
            .lodyFloatingSurface(shape, LodyElevations.md, outline = false)
            .animateContentSize()
            .padding(LodySpacing.sm),
    ) {
        AnimatedVisibility(
            attachments.isNotEmpty(),
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            ComposerAttachmentStrip(
                attachments = attachments,
                onRemoveAttachment = onRemoveAttachment,
                removeEnabled = !busy,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    horizontal = LodySpacing.sm,
                    vertical = LodySpacing.xs,
                ),
            )
        }
        if (busy) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
        val fieldScrollState = rememberScrollState()
        var fieldLayout by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
        val bodyLineHeight = with(LocalDensity.current) {
            if (type.body.lineHeight.isSp) type.body.lineHeight.toDp() else 22.dp
        }
        val maxExpandedFieldHeight = bodyLineHeight * 10
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = LodySpacing.xs)
                .heightIn(max = maxExpandedFieldHeight)
                .verticalScroll(fieldScrollState),
        ) {
            BasicTextField(
                readOnly = busy,
                value = prompt,
                visualTransformation = referencePresentation,
                onValueChange = onPromptChange,
                onTextLayout = { fieldLayout = it },
                textStyle = type.body.copy(color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accentDefault),
                minLines = if (focused) 3 else 1,
                maxLines = Int.MAX_VALUE,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
                    .onFocusChanged { focused = it.isFocused; onFocusChange(it.isFocused) }
                    .padding(horizontal = LodySpacing.sm)
                    .semantics { contentDescription = placeholder },
                decorationBox = { inner ->
                    Box(
                        modifier = Modifier.drawInlineTextPills(layoutProvider = { fieldLayout }),
                    ) {
                        if (prompt.text.isEmpty()) Text(placeholder, style = type.body, color = colors.textPlaceholder)
                        inner()
                    }
                },
            )
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            ComposerButton(LodyIcons.Plus, stringResource(R.string.create_attach), onAttach)
            // The run-config chip: assistant mark + model · effort · mode (mode dimmed), as iOS.
            Row(
                Modifier
                    .weight(1f)
                    .heightIn(min = LodySize.controlMd)
                    .clip(RoundedCornerShape(LodyRadius.md))
                    .clickable(role = Role.Button, onClick = onRunConfig)
                    .padding(horizontal = LodySpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
            ) {
                // An Agent Role leads with its emoji instead of the assistant's mark (web's Role face).
                if (roleEmoji != null) Text(roleEmoji, style = type.subhead)
                else AgentMark(agentCliType, agentType, colors.iconSecondary, Modifier.size(LodyIconSize.sm))
                fun label(named: Boolean) = buildAnnotatedString {
                    if (!agentReady || face.isEmpty()) {
                        withStyle(SpanStyle(color = colors.textTertiary)) { append(waiting) }
                    } else {
                        // With the Role's name, model · effort recede to secondary ink.
                        if (named) withStyle(SpanStyle(color = colors.textPrimary)) { append(roleName.orEmpty()); append("   ") }
                        face.forEachIndexed { index, part ->
                            if (index > 0) withStyle(SpanStyle(color = colors.textTertiary)) { append("  ·  ") }
                            withStyle(SpanStyle(color = if (named) colors.textSecondary else colors.textPrimary)) { append(part) }
                        }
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
                ModeMark(mode, modeLabel)

            }
            app.lody.android.chat.SessionUsageButton(usage)
            val ready = enabled && (prompt.text.isNotBlank() || attachments.isNotEmpty())
            val send = stringResource(R.string.create_send)
            LodyFilledIconButton(
                onClick = onSend, enabled = ready,
                modifier = Modifier.size(LodySize.controlSm).semantics { contentDescription = send },
                colors = androidx.compose.material3.IconButtonDefaults.filledIconButtonColors(
                    containerColor = colors.accentSolid, contentColor = colors.textOnAccent,
                    disabledContainerColor = colors.fillSecondary, disabledContentColor = colors.iconTertiary,
                ),
            ) {
                Icon(LodyIcons.Send, contentDescription = null, tint = if (ready) colors.textOnAccent else colors.iconTertiary, modifier = Modifier.size(LodyIconSize.sm))
            }
        }
    }
}

/** The run-config chip's permission face: a glyph per known mode, `Auto` for auto modes, else nothing. */
@Composable
internal fun ModeMark(mode: String?, label: String?) {
    val colors = LodyTheme.colors
    val warning = mode in listOf("agent-full-access", "danger-full-access", "dontAsk", "bypassPermissions", "yolo", "always-approve")
    val icon = when {
        warning -> LodyIcons.PermissionWarning
        mode == "agent" || mode == "default" -> LodyIcons.PermissionDefault
        mode == "read-only" -> LodyIcons.Eye
        mode == "acceptEdits" -> LodyIcons.Edit
        mode == "plan" -> LodyIcons.PermissionPlan
        else -> null
    }
    if (icon != null) Icon(icon, contentDescription = label, tint = if (warning) colors.warningDefault else colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
    if (mode == "auto" || mode == "agent-auto-review") Text(stringResource(R.string.create_mode_auto), style = LodyTheme.typography.caption, color = colors.textSecondary)
}

@Composable
private fun ComposerButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.semantics { contentDescription = label }.widthIn(min = LodySize.controlMd)) {
        Icon(icon, contentDescription = null, tint = LodyTheme.colors.iconPrimary, modifier = Modifier.size(LodyIconSize.md))
    }
}

/** Clear focus as well as hiding IME so it does not reopen after a picker closes. */
@Composable
internal fun rememberKeyboardDismissal(): () -> Unit {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    return remember(focus, keyboard) { { focus.clearFocus(); keyboard?.hide(); Unit } }
}
