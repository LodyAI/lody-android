package app.lody.android.home

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.cloud.WorkspaceCreationAvailability
import app.lody.android.designsystem.*
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** Host-provided trigger for opening [CreateWorkspaceSheet] without prop-drilling through top bars. */
internal val LocalCreateWorkspace = staticCompositionLocalOf<(() -> Unit)?>(defaultFactory = { null })

private val WorkspaceIconSize = 96.dp

private sealed interface GeneralMutation {
    data object Idle : GeneralMutation
    data object SavingName : GeneralMutation
    data object UploadingIcon : GeneralMutation
    data object Deleting : GeneralMutation
}

/**
 * Glass form sheet for creating a standard workspace, matching iOS `CreateWorkspaceController` and
 * Web `MobileCreateWorkspaceSheet` (availability check, free-limit guard, duplicate-submit fence).
 */
@Composable
internal fun CreateWorkspaceSheet(
    userId: String?,
    service: WorkspaceOrganizationService?,
    onDismiss: () -> Unit,
    onCreated: (Workspace) -> Unit = {},
) {
    if (userId == null || service == null) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val tasks = rememberCoroutineScope()
    val initialUserId = remember { userId }
    LaunchedEffect(userId) {
        if (userId != initialUserId) onDismiss()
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

    fun submit() {
        if (!canSubmit) return
        submitting = true
        failure = null
        tasks.launch {
            try {
                val created = service.createWorkspace(userId, trimmed)
                onCreated(created)
                onDismiss()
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

    LodyGlassFormSheet(
        title = stringResource(if (limit != null) R.string.workspace_create_limit_title else R.string.workspace_create_title),
        closeLabel = stringResource(R.string.settings_agent_cancel),
        onDismiss = onDismiss,
        dismissEnabled = !submitting,
    ) {
        if (limit != null) {
            LodyFormNotice(
                listOf(
                    stringResource(R.string.workspace_create_limit_description),
                    stringResource(R.string.workspace_create_free_limit_reached, limit.current, limit.limit),
                ),
                LodyNoticeTone.Warning,
            )
            LodyGlassCapsuleButton(stringResource(R.string.preview_ok), onDismiss, Modifier.fillMaxWidth())
            return@LodyGlassFormSheet
        }
        LodyFormSection(
            header = stringResource(R.string.home_settings_workspace),
            footer = stringResource(R.string.workspace_create_description),
        ) {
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

/**
 * Settings › General (iOS `WorkspaceEditorController` + Web Workspace General): workspace icon
 * upload, workspace rename (owner/admin), and owner-only Danger Zone › Delete Workspace with atomic
 * role + billing-guard resolution and type-to-confirm protection. Glass header and actions over an
 * inset grouped page.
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

    // Skip auto-pop while Delete owns the transition so `onDeleted` finishes its Toast + `onBack()`.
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
    var showBlockedDelete by remember { mutableStateOf(false) }
    // Non-null only while the confirm sheet is open; its value is the scheduled subscription end, if any.
    var confirmDelete by remember { mutableStateOf<DeleteConfirmRequest?>(null) }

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

    Scaffold(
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
        LazyColumn(
            Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()),
            contentPadding = PaddingValues(
                start = LodyLayout.screenPaddingX,
                end = LodyLayout.screenPaddingX,
                bottom = padding.calculateBottomPadding() + LodySpacing.xxl,
            ),
            verticalArrangement = Arrangement.spacedBy(LodyLayout.sectionGap),
        ) {
            when (access) {
                WorkspaceGeneralAccess.Loading -> item(key = "loading") {
                    Box(Modifier.fillMaxWidth().padding(top = LodySpacing.sm), contentAlignment = Alignment.Center) {
                        LodyLoadingIndicator(Modifier.size(LodySize.controlSm), color = colors.accentDefault)
                    }
                }
                WorkspaceGeneralAccess.Failed -> item(key = "failed") {
                    Row(
                        Modifier.fillMaxWidth().padding(top = LodySpacing.sm),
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
                WorkspaceIconPicker(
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
                    header = stringResource(R.string.workspace_edit_name),
                    footer = stringResource(
                        if (readyAccess is WorkspaceGeneralAccess.Ready.ReadOnly) R.string.workspace_edit_read_only_hint
                        else R.string.workspace_edit_name_footer,
                    ),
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
                    LodyFormSection(
                        header = stringResource(R.string.workspace_delete_section),
                        footer = stringResource(
                            if (encrypted) R.string.workspace_delete_encrypted_description else R.string.workspace_delete_description,
                        ),
                    ) {
                        LodyFormActionRow(
                            title = stringResource(R.string.workspace_delete_button),
                            icon = LodyIcons.Trash,
                            tint = colors.dangerDefault,
                            enabled = !busy,
                            onClick = {
                                when (val policy = ownerAccess.deletePolicy) {
                                    WorkspaceDeletePolicy.BlockedActiveSubscription -> showBlockedDelete = true
                                    WorkspaceDeletePolicy.Allowed -> confirmDelete = DeleteConfirmRequest(null)
                                    is WorkspaceDeletePolicy.CancelScheduled -> confirmDelete = DeleteConfirmRequest(policy.endDateMillis)
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    if (showBlockedDelete) {
        LodyGlassFormSheet(
            title = stringResource(R.string.workspace_delete_blocked_title),
            closeLabel = stringResource(R.string.settings_agent_cancel),
            onDismiss = { showBlockedDelete = false },
        ) {
            LodyFormNotice(listOf(stringResource(R.string.workspace_delete_blocked_message)), LodyNoticeTone.Warning)
            LodyGlassCapsuleButton(stringResource(R.string.preview_ok), { showBlockedDelete = false }, Modifier.fillMaxWidth())
        }
    }

    val request = confirmDelete
    if (request != null && service != null) {
        DeleteWorkspaceConfirmSheet(
            workspaceName = workspace.name,
            encrypted = encrypted,
            cancelScheduledEndMillis = request.cancelScheduledEndMillis,
            onDismiss = { confirmDelete = null },
            onConfirm = {
                mutation = GeneralMutation.Deleting
                try {
                    service.deleteWorkspace(scope, encrypted)
                } catch (error: Throwable) {
                    mutation = GeneralMutation.Idle
                    throw error
                }
            },
            onDeleted = {
                confirmDelete = null
                Toast.makeText(context, deletedMsg, Toast.LENGTH_SHORT).show()
                onBack()
            },
        )
    }
}

/** Open confirm sheet; built only from a permitting [WorkspaceDeletePolicy]. */
private data class DeleteConfirmRequest(val cancelScheduledEndMillis: Long?)

@Composable
private fun WorkspaceIconPicker(image: String?, initial: String, canEdit: Boolean, busy: Boolean, uploading: Boolean, onPick: () -> Unit) {
    val colors = LodyTheme.colors
    val changeIconLabel = stringResource(R.string.workspace_edit_change_icon)
    Column(
        Modifier.fillMaxWidth().padding(top = LodySpacing.md),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Box(
            Modifier
                .size(WorkspaceIconSize)
                .clip(CircleShape)
                .then(if (canEdit && !busy) Modifier.clickable(role = Role.Button, onClick = onPick) else Modifier)
                .semantics { if (canEdit) contentDescription = changeIconLabel },
            contentAlignment = Alignment.Center,
        ) {
            Avatar(image, initial, WorkspaceIconSize)
            if (uploading) {
                Box(Modifier.matchParentSize().background(colors.overlayScrim), contentAlignment = Alignment.Center) {
                    LodyLoadingIndicator(Modifier.size(LodySize.controlSm), color = colors.textOnAccent)
                }
            }
        }
        if (canEdit) {
            LodyGlassCapsuleButton(stringResource(R.string.workspace_edit_change_icon_button), onPick, enabled = !busy)
        }
    }
}

/**
 * Type-to-confirm deletion sheet. Constructible only after [WorkspaceDeletePolicy] permits
 * deletion (`Allowed` or `CancelScheduled`), never for blocked subscriptions or non-owners.
 * Refuses dismissal while the delete request is in flight.
 */
@Composable
internal fun DeleteWorkspaceConfirmSheet(
    workspaceName: String,
    encrypted: Boolean,
    cancelScheduledEndMillis: Long?,
    onDismiss: () -> Unit,
    onConfirm: suspend () -> Unit,
    onDeleted: () -> Unit,
) {
    val tasks = rememberCoroutineScope()
    var typed by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<WorkspaceMembersFailure?>(null) }
    val matches = typed == workspaceName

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

    LodyGlassFormSheet(
        title = stringResource(R.string.workspace_delete_confirm_title),
        closeLabel = stringResource(R.string.settings_agent_cancel),
        onDismiss = onDismiss,
        dismissEnabled = !deleting,
    ) {
        Text(
            stringResource(R.string.workspace_delete_confirm_description, workspaceName),
            style = LodyTheme.typography.footnote,
            color = LodyTheme.colors.textSecondary,
            modifier = Modifier.padding(horizontal = LodySpacing.xs),
        )
        if (encrypted) {
            LodyFormNotice(
                listOf(stringResource(R.string.workspace_delete_encrypted_loss), stringResource(R.string.workspace_delete_encrypted_downloaded)),
                LodyNoticeTone.Danger,
            )
        }
        if (cancelScheduledEndMillis != null) {
            val formatted = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(cancelScheduledEndMillis))
            LodyFormNotice(listOf(stringResource(R.string.workspace_delete_canceling_warning, formatted)), LodyNoticeTone.Warning)
        }
        LodyFormSection(header = stringResource(R.string.workspace_delete_type_to_confirm, workspaceName)) {
            LodyFormTextField(
                value = typed,
                onValueChange = { typed = it.take(160); failure = null },
                placeholder = stringResource(R.string.workspace_delete_input_placeholder),
                enabled = !deleting,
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
