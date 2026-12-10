package app.lody.android.home

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.cloud.WorkspaceCreationAvailability
import app.lody.android.designsystem.*
import app.lody.android.designsystem.LodyDropdownMenu as DropdownMenu
import app.lody.android.designsystem.LodyDropdownMenuItem as DropdownMenuItem
import app.lody.android.navigation.BackGestureContent
import app.lody.android.navigation.pushTransition
import app.lody.android.navigation.rememberBackGesture
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** Host-provided trigger for pushing [CreateWorkspaceScreen] without prop-drilling through top bars. */
internal val LocalCreateWorkspace = staticCompositionLocalOf<(() -> Unit)?>(defaultFactory = { null })

private val WorkspaceIconSize = 96.dp
private val CreatePreviewIconSize = 80.dp
private val AvatarEditBadgeSize = 32.dp
private val StatusHeroIconSize = 64.dp

private sealed interface GeneralMutation {
    data object Idle : GeneralMutation
    data object SavingName : GeneralMutation
    data object UploadingIcon : GeneralMutation
    data object Deleting : GeneralMutation
}

private sealed interface GeneralRoute {
    data object Root : GeneralRoute
    data class Delete(val policy: WorkspaceDeletePolicy) : GeneralRoute
}

/**
 * Full-screen pushed page (compact) / modal page (regular) for creating a standard workspace:
 * live monogram preview, single focused input card, glass primary CTA, and icon-led quota state.
 */
@Composable
internal fun CreateWorkspaceScreen(
    userId: String?,
    service: WorkspaceOrganizationService?,
    onBack: () -> Unit,
    onCreated: (Workspace) -> Unit = {},
) {
    if (userId == null || service == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val colors = LodyTheme.colors
    val tasks = rememberCoroutineScope()
    val initialUserId = remember { userId }
    LaunchedEffect(userId) {
        if (userId != initialUserId) onBack()
    }
    var name by remember { mutableStateOf("") }
    var availability by remember { mutableStateOf<WorkspaceCreationAvailability?>(null) }
    var submitting by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<WorkspaceMembersFailure?>(null) }

    LaunchedEffect(userId, service) {
        availability = service.creationAvailability(userId)
    }

    val limit = availability?.takeIf { !it.canCreateFree }
    val trimmed = name.trim()
    val canSubmit = !submitting && limit == null && trimmed.isNotEmpty()

    BackHandler(enabled = submitting) { /* Keep page pinned until in-flight creation settles. */ }

    fun submit() {
        if (!canSubmit) return
        submitting = true
        failure = null
        tasks.launch {
            try {
                val created = service.createWorkspace(userId, trimmed)
                onCreated(created)
                onBack()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: WorkspaceMembersFailure) {
                failure = error
            } catch (_: Exception) {
                failure = WorkspaceMembersFailure("request_failed")
            } finally {
                submitting = false
            }
        }
    }

    Scaffold(
        containerColor = colors.bgGrouped,
        topBar = {
            LodyGlassPageHeader(
                title = stringResource(if (limit != null) R.string.workspace_create_limit_title else R.string.workspace_create_title),
                backLabel = stringResource(R.string.settings_agent_back),
                onBack = onBack,
                backEnabled = !submitting,
            )
        },
    ) { padding ->
        CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides colors.bgGrouped) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = padding.calculateTopPadding())
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(
                        start = LodyLayout.screenPaddingX,
                        end = LodyLayout.screenPaddingX,
                        top = LodySpacing.xxl,
                        bottom = padding.calculateBottomPadding() + LodySpacing.xxl,
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(LodyLayout.sectionGap),
            ) {
                if (limit != null) {
                    Spacer(Modifier.height(LodySpacing.md))
                    Box(
                        Modifier.size(StatusHeroIconSize).clip(CircleShape).background(colors.warningSubtle),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(LodyIcons.Lock, contentDescription = null, tint = colors.warningOnSubtle, modifier = Modifier.size(LodyIconSize.xl))
                    }
                    Text(
                        "${limit.current} / ${limit.limit}",
                        style = LodyTheme.typography.title,
                        color = colors.textPrimary,
                    )
                    Text(
                        stringResource(R.string.workspace_create_free_limit_reached, limit.current, limit.limit),
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = LodySpacing.lg),
                    )
                    LodyGlassCapsuleButton(stringResource(R.string.preview_ok), onBack, Modifier.fillMaxWidth())
                    return@Column
                }

                Avatar(null, trimmed.take(1).uppercase().ifEmpty { "+" }, CreatePreviewIconSize)

                LodyFormSection {
                    LodyFormTextField(
                        value = name,
                        onValueChange = { name = it.take(120); failure = null },
                        placeholder = stringResource(R.string.workspace_create_name_placeholder),
                        enabled = !submitting,
                        autoFocus = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submit() }),
                    )
                }

                failure?.let { error ->
                    LodyFormNotice(
                        listOf(stringResource(if (error.isFreeLimitReached) R.string.workspace_create_free_limit_generic else R.string.workspace_create_failed)),
                        LodyNoticeTone.Danger,
                    )
                }

                LodyGlassCapsuleButton(
                    text = stringResource(if (submitting) R.string.workspace_create_submitting else R.string.workspace_create_submit),
                    onClick = ::submit,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = trimmed.isNotEmpty(),
                    loading = submitting,
                )
            }
        }
    }
}

/**
 * Settings › General: tappable workspace avatar with corner edit badge + glass menu, clean name
 * card with top-right glass Save check, and owner-only Delete Workspace push row leading to the
 * dedicated [DeleteWorkspaceScreen] (unwinding straight back to Settings root after deletion).
 */
@Composable
internal fun WorkspaceGeneralScreen(
    service: WorkspaceOrganizationService?,
    scope: RuntimeScope?,
    workspace: Workspace?,
    onBack: () -> Unit,
) {
    val colors = LodyTheme.colors
    val context = LocalContext.current
    val tasks = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    val activeWorkspaceId = workspace?.id
    val initialWorkspaceId = remember(scope?.accountId) { activeWorkspaceId }
    var mutation by remember(scope) { mutableStateOf<GeneralMutation>(GeneralMutation.Idle) }

    // Skip auto-pop while Delete owns the transition so `onDeleted` finishes its Toast + unwind.
    LaunchedEffect(activeWorkspaceId, scope, mutation) {
        if (mutation is GeneralMutation.Deleting) return@LaunchedEffect
        if (scope == null || workspace == null || (initialWorkspaceId != null && activeWorkspaceId != initialWorkspaceId)) {
            onBack()
        }
    }
    if (scope == null || workspace == null) return

    val encrypted = workspace.contentMode == WorkspaceContentMode.E2EE
    var access by remember(scope) { mutableStateOf<WorkspaceGeneralAccess>(WorkspaceGeneralAccess.Loading) }
    var loadRevision by remember(scope) { mutableIntStateOf(0) }
    var draftName by remember(scope, workspace.name) { mutableStateOf(workspace.name) }
    var route by remember(scope) { mutableStateOf<GeneralRoute>(GeneralRoute.Root) }

    val renameFailedMsg = stringResource(R.string.workspace_edit_rename_failed)
    val renameSavedMsg = stringResource(R.string.workspace_edit_saved)
    val iconFailedMsg = stringResource(R.string.workspace_edit_icon_upload_failed)
    val iconInvalidMsg = stringResource(R.string.workspace_edit_invalid_icon)
    val deletedMsg = stringResource(R.string.workspace_delete_success)

    LaunchedEffect(service, scope, loadRevision) {
        if (service == null) {
            access = WorkspaceGeneralAccess.Failed
            return@LaunchedEffect
        }
        access = WorkspaceGeneralAccess.Loading
        access = service.loadGeneralAccess(scope) ?: WorkspaceGeneralAccess.Failed
    }

    val busy = mutation !is GeneralMutation.Idle
    val readyAccess = access as? WorkspaceGeneralAccess.Ready
    val canEdit = readyAccess?.canEdit == true
    val ownerAccess = readyAccess as? WorkspaceGeneralAccess.Ready.Owner
    val trimmedName = draftName.trim()
    val canSaveName = !busy && canEdit && trimmedName.isNotEmpty() && trimmedName != workspace.name

    fun saveName() {
        val svc = service ?: return
        if (!canSaveName) return
        mutation = GeneralMutation.SavingName
        tasks.launch {
            try {
                svc.renameWorkspace(scope, trimmedName)
                snackbar.showSnackbar(renameSavedMsg)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                snackbar.showSnackbar(renameFailedMsg)
            } finally {
                mutation = GeneralMutation.Idle
            }
        }
    }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val svc = service ?: return@rememberLauncherForActivityResult
        if (uri == null || busy || !canEdit) return@rememberLauncherForActivityResult
        mutation = GeneralMutation.UploadingIcon
        tasks.launch {
            try {
                val bytes = WorkspaceIconCodec.encodeJpeg(context.contentResolver, uri)
                svc.uploadWorkspaceIcon(scope, bytes)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: WorkspaceMembersFailure) {
                snackbar.showSnackbar(if (failure.code == "invalid_icon") iconInvalidMsg else iconFailedMsg)
            } catch (_: Exception) {
                snackbar.showSnackbar(iconFailedMsg)
            } finally {
                mutation = GeneralMutation.Idle
            }
        }
    }
    val pickIcon = { photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }

    val back = rememberBackGesture(
        enabled = route is GeneralRoute.Delete && mutation !is GeneralMutation.Deleting,
        pages = { route.takeIf { it is GeneralRoute.Delete }?.let { it to GeneralRoute.Root } },
        onBack = { route = GeneralRoute.Root },
    )
    BackGestureContent(
        route,
        back,
        isRoot = { it is GeneralRoute.Root },
        modifier = Modifier.fillMaxSize(),
        transitionSpec = { pushTransition(popping = targetState is GeneralRoute.Root) },
        label = "workspace-general-navigation",
    ) { destination ->
        when (destination) {
            GeneralRoute.Root -> Scaffold(
                containerColor = colors.bgGrouped,
                snackbarHost = { SnackbarHost(snackbar) },
                topBar = {
                    LodyGlassPageHeader(
                        title = stringResource(R.string.settings_workspace_general),
                        backLabel = stringResource(R.string.settings_agent_back),
                        onBack = onBack,
                        backEnabled = !busy,
                    ) {
                        if (canEdit) {
                            LodyRoundGlassButton(
                                icon = LodyIcons.Check,
                                contentDescription = stringResource(R.string.workspace_edit_save),
                                onClick = ::saveName,
                                iconTint = colors.accentDefault,
                                fillAlpha = LodyOpacity.glassControlFill,
                                enabled = canSaveName,
                            )
                        }
                    }
                },
            ) { padding ->
                CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides colors.bgGrouped) {
                    LazyColumn(
                        Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()),
                        contentPadding = PaddingValues(
                            start = LodyLayout.screenPaddingX,
                            end = LodyLayout.screenPaddingX,
                            top = LodySpacing.md,
                            bottom = padding.calculateBottomPadding() + LodySpacing.xxl,
                        ),
                        verticalArrangement = Arrangement.spacedBy(LodyLayout.sectionGap),
                    ) {
                        when (access) {
                            WorkspaceGeneralAccess.Loading -> item(key = "loading") {
                                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    LodyLoadingIndicator(Modifier.size(LodySize.controlSm), color = colors.accentDefault)
                                }
                            }
                            WorkspaceGeneralAccess.Failed -> item(key = "failed") {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                                ) {
                                    Text(
                                        stringResource(R.string.workspace_members_unavailable),
                                        Modifier.weight(1f),
                                        style = LodyTheme.typography.footnote,
                                        color = colors.textSecondary,
                                    )
                                    LodyGlassCapsuleButton(stringResource(R.string.chat_retry), onClick = { loadRevision += 1 })
                                }
                            }
                            is WorkspaceGeneralAccess.Ready -> Unit
                        }
                        item(key = "icon") {
                            WorkspaceAvatarMenu(
                                image = workspace.image,
                                initial = draftName.trim().ifEmpty { workspace.name }.take(1).uppercase().ifEmpty { "?" },
                                canEdit = canEdit,
                                busy = busy,
                                uploading = mutation is GeneralMutation.UploadingIcon,
                                onPick = pickIcon,
                            )
                        }
                        item(key = "name") {
                            LodyFormSection(
                                footer = if (readyAccess is WorkspaceGeneralAccess.Ready.ReadOnly) {
                                    stringResource(R.string.workspace_edit_read_only_hint)
                                } else null,
                            ) {
                                LodyFormTextField(
                                    value = draftName,
                                    onValueChange = { draftName = it.take(120) },
                                    placeholder = stringResource(R.string.workspace_edit_placeholder),
                                    enabled = canEdit && !busy,
                                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                                    keyboardActions = KeyboardActions(onDone = { saveName() }),
                                )
                            }
                        }
                        if (ownerAccess != null) {
                            item(key = "danger") {
                                LodyFormSection {
                                    LodyFormActionRow(
                                        title = stringResource(R.string.workspace_delete_button),
                                        icon = LodyIcons.Trash,
                                        tint = colors.dangerDefault,
                                        enabled = !busy,
                                        chevron = true,
                                        onClick = { route = GeneralRoute.Delete(ownerAccess.deletePolicy) },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            is GeneralRoute.Delete -> DeleteWorkspaceScreen(
                workspace = workspace,
                policy = destination.policy,
                onBack = { route = GeneralRoute.Root },
                onConfirm = {
                    val svc = service ?: throw WorkspaceMembersFailure("request_failed")
                    mutation = GeneralMutation.Deleting
                    try {
                        svc.deleteWorkspace(scope, encrypted)
                    } catch (error: Throwable) {
                        mutation = GeneralMutation.Idle
                        throw error
                    }
                },
                onDeleted = {
                    Toast.makeText(context, deletedMsg, Toast.LENGTH_SHORT).show()
                    // Unwind straight past the deleted workspace's General page to Settings root.
                    onBack()
                },
            )
        }
    }
}

/**
 * Centered workspace avatar with a compact bottom-end glass edit badge; tapping the avatar opens a
 * glass menu directly (no verbose text button underneath).
 */
@Composable
private fun WorkspaceAvatarMenu(
    image: String?,
    initial: String,
    canEdit: Boolean,
    busy: Boolean,
    uploading: Boolean,
    onPick: () -> Unit,
) {
    val colors = LodyTheme.colors
    val changeIconLabel = stringResource(R.string.workspace_edit_change_icon)
    var menuOpen by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxWidth().padding(top = LodySpacing.sm), contentAlignment = Alignment.Center) {
        Box {
            Box(
                Modifier
                    .size(WorkspaceIconSize)
                    .then(if (canEdit && !busy) Modifier.clickable(role = Role.Button) { menuOpen = true } else Modifier)
                    .semantics { if (canEdit) contentDescription = changeIconLabel },
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.matchParentSize().clip(CircleShape), contentAlignment = Alignment.Center) {
                    Avatar(image, initial, WorkspaceIconSize)
                    if (uploading) {
                        Box(Modifier.matchParentSize().background(colors.overlayScrim), contentAlignment = Alignment.Center) {
                            LodyLoadingIndicator(Modifier.size(LodySize.controlSm), color = colors.textOnAccent)
                        }
                    }
                }
                if (canEdit && !uploading) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(AvatarEditBadgeSize)
                            .lodyFloatingCapsule(fillAlpha = LodyOpacity.glassControlFill),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            LodyIcons.Edit,
                            contentDescription = null,
                            tint = colors.iconPrimary,
                            modifier = Modifier.size(LodyIconSize.sm),
                        )
                    }
                }
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.workspace_edit_change_icon_button)) },
                    leadingIcon = { Icon(LodyIcons.Image, contentDescription = null, modifier = Modifier.size(LodyIconSize.md)) },
                    onClick = {
                        menuOpen = false
                        onPick()
                    },
                )
            }
        }
    }
}

/**
 * Dedicated next-level page for deleting a workspace, pushed from Settings › General.
 * Handles both the active-subscription block and type-to-confirm deletion with native back-stack
 * unwind straight to Settings root on completion.
 */
@Composable
internal fun DeleteWorkspaceScreen(
    workspace: Workspace,
    policy: WorkspaceDeletePolicy,
    onBack: () -> Unit,
    onConfirm: suspend () -> Unit,
    onDeleted: () -> Unit,
) {
    val colors = LodyTheme.colors
    val tasks = rememberCoroutineScope()
    val encrypted = workspace.contentMode == WorkspaceContentMode.E2EE
    var typed by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<WorkspaceMembersFailure?>(null) }
    val matches = typed == workspace.name

    BackHandler(enabled = deleting) { /* Prevent escaping mid-request. */ }

    fun submit() {
        if (deleting || !matches) return
        deleting = true
        failure = null
        tasks.launch {
            try {
                onConfirm()
                onDeleted()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: WorkspaceMembersFailure) {
                failure = error
            } catch (_: Exception) {
                failure = WorkspaceMembersFailure("request_failed")
            } finally {
                deleting = false
            }
        }
    }

    Scaffold(
        containerColor = colors.bgGrouped,
        topBar = {
            LodyGlassPageHeader(
                title = stringResource(R.string.workspace_delete_button),
                backLabel = stringResource(R.string.settings_agent_back),
                onBack = onBack,
                backEnabled = !deleting,
            )
        },
    ) { padding ->
        CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides colors.bgGrouped) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = padding.calculateTopPadding())
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(
                        start = LodyLayout.screenPaddingX,
                        end = LodyLayout.screenPaddingX,
                        top = LodySpacing.lg,
                        bottom = padding.calculateBottomPadding() + LodySpacing.xxl,
                    ),
                verticalArrangement = Arrangement.spacedBy(LodyLayout.sectionGap),
            ) {
                if (policy is WorkspaceDeletePolicy.BlockedActiveSubscription) {
                    Column(
                        Modifier.fillMaxWidth().padding(top = LodySpacing.xxl),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
                    ) {
                        Box(
                            Modifier.size(StatusHeroIconSize).clip(CircleShape).background(colors.warningSubtle),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(LodyIcons.Alert, contentDescription = null, tint = colors.warningOnSubtle, modifier = Modifier.size(LodyIconSize.xl))
                        }
                        Text(
                            stringResource(R.string.workspace_delete_blocked_title),
                            style = LodyTheme.typography.headline,
                            color = colors.textPrimary,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            stringResource(R.string.workspace_delete_blocked_message),
                            style = LodyTheme.typography.footnote,
                            color = colors.textSecondary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = LodySpacing.lg),
                        )
                        Spacer(Modifier.height(LodySpacing.sm))
                        LodyGlassCapsuleButton(stringResource(R.string.preview_ok), onBack, Modifier.fillMaxWidth())
                    }
                    return@Column
                }

                // Visual workspace identity card so the target is unmistakable at a glance.
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(LodyRadius.lg))
                        .background(colors.bgRaised)
                        .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                ) {
                    Avatar(workspace.image, workspace.name.take(1).uppercase().ifEmpty { "?" }, LodySize.touchTarget)
                    Text(
                        workspace.name,
                        Modifier.weight(1f),
                        style = LodyTheme.typography.bodyEmphasis,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (encrypted) {
                        Icon(LodyIcons.Lock, contentDescription = "E2EE", tint = colors.textSecondary, modifier = Modifier.size(LodyIconSize.md))
                    }
                }

                if (encrypted) {
                    LodyFormNotice(
                        listOf(
                            stringResource(R.string.workspace_delete_encrypted_loss),
                            stringResource(R.string.workspace_delete_encrypted_downloaded),
                        ),
                        LodyNoticeTone.Danger,
                    )
                } else {
                    LodyFormNotice(listOf(stringResource(R.string.workspace_delete_description)), LodyNoticeTone.Danger)
                }

                val cancelEndMillis = (policy as? WorkspaceDeletePolicy.CancelScheduled)?.endDateMillis
                if (cancelEndMillis != null) {
                    val formatted = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(cancelEndMillis))
                    LodyFormNotice(listOf(stringResource(R.string.workspace_delete_canceling_warning, formatted)), LodyNoticeTone.Warning)
                }

                LodyFormSection(header = stringResource(R.string.workspace_delete_type_to_confirm, workspace.name)) {
                    LodyFormTextField(
                        value = typed,
                        onValueChange = { typed = it.take(160); failure = null },
                        placeholder = stringResource(R.string.workspace_delete_input_placeholder),
                        enabled = !deleting,
                        autoFocus = true,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submit() }),
                    )
                }

                failure?.let { error ->
                    val message = when {
                        error.isDeletionInProgress -> stringResource(R.string.workspace_delete_in_progress)
                        error.isActiveSubscription -> stringResource(R.string.workspace_delete_blocked_message)
                        else -> stringResource(R.string.workspace_delete_failed)
                    }
                    LodyFormNotice(listOf(message), LodyNoticeTone.Danger)
                }

                LodyGlassCapsuleButton(
                    text = stringResource(if (deleting) R.string.workspace_delete_deleting else R.string.workspace_delete_confirm_button),
                    onClick = ::submit,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = matches,
                    loading = deleting,
                    role = LodyGlassButtonRole.Destructive,
                )
            }
        }
    }
}
