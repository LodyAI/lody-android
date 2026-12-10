package app.lody.android.home

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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

/** Host-provided trigger for opening [CreateWorkspaceDialog] without prop-drilling through top bars. */
internal val LocalCreateWorkspace = staticCompositionLocalOf<(() -> Unit)?>(defaultFactory = { null })

private sealed interface GeneralMutation {
    data object Idle : GeneralMutation
    data object SavingName : GeneralMutation
    data object UploadingIcon : GeneralMutation
    data object Deleting : GeneralMutation
}

/**
 * Dialog for creating a new standard workspace, matching iOS `CreateWorkspaceController` and
 * Web `MobileCreateWorkspaceSheet` (availability check, free-limit guard, duplicate-submit fence).
 */
@Composable
internal fun CreateWorkspaceDialog(
    userId: String?,
    service: WorkspaceOrganizationService?,
    onDismiss: () -> Unit,
    onCreated: (Workspace) -> Unit = {},
) {
    if (userId == null || service == null) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val colors = LodyTheme.colors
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

    val blockedByLimit = availability?.canCreateFree == false
    val trimmed = name.trim()
    val canSubmit = !submitting && !blockedByLimit && trimmed.isNotEmpty()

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

    AlertDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        containerColor = colors.bgOverlay,
        title = {
            Text(
                stringResource(
                    if (blockedByLimit) R.string.workspace_create_limit_title else R.string.workspace_create_title,
                ),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
                Text(
                    stringResource(
                        if (blockedByLimit) R.string.workspace_create_limit_description else R.string.workspace_create_description,
                    ),
                    style = LodyTheme.typography.footnote,
                    color = colors.textSecondary,
                )
                if (blockedByLimit && availability != null) {
                    val info = availability!!
                    Text(
                        stringResource(R.string.workspace_create_free_limit_reached, info.current, info.limit),
                        style = LodyTheme.typography.footnote,
                        color = colors.warningDefault,
                    )
                } else {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.take(120); failure = null },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !submitting,
                        singleLine = true,
                        label = { Text(stringResource(R.string.workspace_edit_name)) },
                        placeholder = { Text(stringResource(R.string.workspace_create_name_placeholder)) },
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Words,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(onDone = { submit() }),
                    )
                }
                failure?.let { error ->
                    val message = if (error.isFreeLimitReached) {
                        stringResource(R.string.workspace_create_free_limit_generic)
                    } else {
                        stringResource(R.string.workspace_create_failed)
                    }
                    Text(message, style = LodyTheme.typography.footnote, color = colors.dangerDefault)
                }
            }
        },
        confirmButton = {
            if (!blockedByLimit) {
                LodyTextButton(enabled = canSubmit, onClick = { submit() }) {
                    Text(
                        stringResource(
                            if (submitting) R.string.workspace_create_submitting else R.string.workspace_create_submit,
                        ),
                    )
                }
            } else {
                LodyTextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.preview_ok))
                }
            }
        },
        dismissButton = if (!blockedByLimit) {
            {
                LodyTextButton(onClick = onDismiss, enabled = !submitting) {
                    Text(stringResource(R.string.settings_agent_cancel))
                }
            }
        } else null,
    )
}

/**
 * Settings › General (iOS `WorkspaceEditorController` + Web Workspace General):
 * workspace icon upload, workspace rename (owner/admin), and owner-only Danger Zone › Delete Workspace
 * with atomic role + billing-guard resolution and type-to-confirm protection.
 */
@OptIn(ExperimentalMaterial3Api::class)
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
    var confirmDeleteEndMillis by remember { mutableStateOf<Pair<Boolean, Long?>>(false to null) }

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

    Scaffold(
        containerColor = colors.bgBase,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = LodySpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack, enabled = !busy) {
                    Icon(LodyIcons.Back, stringResource(R.string.settings_agent_back))
                }
                Text(
                    stringResource(R.string.settings_workspace_general),
                    Modifier.weight(1f),
                    style = LodyTheme.typography.headline,
                    color = colors.textPrimary,
                )
                if (canEdit) {
                    LodyTextButton(enabled = canSaveName, onClick = { saveName() }) {
                        Text(stringResource(R.string.workspace_edit_save))
                    }
                }
            }
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()),
            contentPadding = PaddingValues(bottom = padding.calculateBottomPadding() + LodySpacing.xxl),
        ) {
            if (access is WorkspaceGeneralAccess.Loading) {
                item(key = "loading") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            }
            if (access is WorkspaceGeneralAccess.Failed) {
                item(key = "failed") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                    ) {
                        Icon(LodyIcons.Alert, null, Modifier.size(LodyIconSize.md), tint = colors.textSecondary)
                        Text(
                            stringResource(R.string.workspace_members_unavailable),
                            Modifier.weight(1f),
                            style = LodyTheme.typography.footnote,
                            color = colors.textSecondary,
                        )
                        TextButton(onClick = { loadRevision += 1 }) { Text(stringResource(R.string.chat_retry)) }
                    }
                }
            }
            item(key = "icon") {
                val changeIconLabel = stringResource(R.string.workspace_edit_change_icon)
                Column(
                    Modifier.fillMaxWidth().padding(vertical = LodySpacing.xl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    Box(
                        modifier = Modifier
                            .size(96.dp)
                            .clip(CircleShape)
                            .then(
                                if (canEdit && !busy) {
                                    Modifier.clickable(role = Role.Button) {
                                        photoPicker.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                        )
                                    }
                                } else Modifier,
                            )
                            .semantics {
                                if (canEdit) contentDescription = changeIconLabel
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Avatar(
                            workspace.image,
                            draftName.trim().ifEmpty { workspace.name }.take(1).uppercase().ifEmpty { "?" },
                            96.dp,
                        )
                        if (mutation is GeneralMutation.UploadingIcon) {
                            Box(
                                Modifier.matchParentSize().background(colors.overlayScrim),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(
                                    Modifier.size(28.dp),
                                    color = colors.textOnAccent,
                                    strokeWidth = 2.5.dp,
                                )
                            }
                        }
                    }
                    if (canEdit) {
                        LodyTextButton(
                            enabled = !busy,
                            onClick = {
                                photoPicker.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                                )
                            },
                        ) {
                            Text(stringResource(R.string.workspace_edit_change_icon_button))
                        }
                    }
                }
            }

            item(key = "name") {
                SettingsGroup(stringResource(R.string.workspace_edit_name)) {
                    Column(Modifier.padding(horizontal = LodySpacing.sm)) {
                        OutlinedTextField(
                            value = draftName,
                            onValueChange = { draftName = it.take(120) },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = canEdit && !busy,
                            readOnly = !canEdit,
                            singleLine = true,
                            placeholder = { Text(stringResource(R.string.workspace_edit_placeholder)) },
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.Words,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(onDone = { saveName() }),
                        )
                        Spacer(Modifier.height(LodySpacing.xs))
                        Text(
                            stringResource(
                                if (readyAccess is WorkspaceGeneralAccess.Ready.ReadOnly) {
                                    R.string.workspace_edit_read_only_hint
                                } else {
                                    R.string.workspace_edit_name_footer
                                },
                            ),
                            style = LodyTheme.typography.footnote,
                            color = colors.textSecondary,
                        )
                    }
                }
            }

            if (ownerAccess != null) {
                item(key = "danger") {
                    Spacer(Modifier.height(LodySpacing.lg))
                    SettingsGroup(stringResource(R.string.workspace_delete_section)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = LodySize.controlLg)
                                .clickable(enabled = !busy) {
                                    when (val policy = ownerAccess.deletePolicy) {
                                        WorkspaceDeletePolicy.BlockedActiveSubscription -> showBlockedDelete = true
                                        WorkspaceDeletePolicy.Allowed -> confirmDeleteEndMillis = true to null
                                        is WorkspaceDeletePolicy.CancelScheduled -> confirmDeleteEndMillis = true to policy.endDateMillis
                                    }
                                }
                                .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                        ) {
                            Icon(
                                LodyIcons.Trash,
                                contentDescription = null,
                                modifier = Modifier.size(LodyIconSize.md),
                                tint = colors.dangerDefault,
                            )
                            Text(
                                stringResource(R.string.workspace_delete_button),
                                style = LodyTheme.typography.body,
                                color = colors.dangerDefault,
                            )
                        }
                        Text(
                            stringResource(
                                if (encrypted) R.string.workspace_delete_encrypted_description else R.string.workspace_delete_description,
                            ),
                            style = LodyTheme.typography.footnote,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(horizontal = LodySpacing.lg, vertical = LodySpacing.xs),
                        )
                    }
                }
            }
        }
    }

    if (showBlockedDelete) {
        AlertDialog(
            onDismissRequest = { showBlockedDelete = false },
            containerColor = colors.bgOverlay,
            title = { Text(stringResource(R.string.workspace_delete_blocked_title)) },
            text = { Text(stringResource(R.string.workspace_delete_blocked_message)) },
            confirmButton = {
                LodyTextButton(onClick = { showBlockedDelete = false }) {
                    Text(stringResource(R.string.preview_ok))
                }
            },
        )
    }

    if (confirmDeleteEndMillis.first && service != null) {
        DeleteWorkspaceConfirmDialog(
            workspaceName = workspace.name,
            encrypted = encrypted,
            cancelScheduledEndMillis = confirmDeleteEndMillis.second,
            onDismiss = { confirmDeleteEndMillis = false to null },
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
                confirmDeleteEndMillis = false to null
                Toast.makeText(context, deletedMsg, Toast.LENGTH_SHORT).show()
                onBack()
            },
        )
    }
}

/**
 * Type-to-confirm deletion dialog. Constructible only after [WorkspaceDeletePolicy] permits
 * deletion (`Allowed` or `CancelScheduled`), never for blocked subscriptions or non-owners.
 */
@Composable
internal fun DeleteWorkspaceConfirmDialog(
    workspaceName: String,
    encrypted: Boolean,
    cancelScheduledEndMillis: Long?,
    onDismiss: () -> Unit,
    onConfirm: suspend () -> Unit,
    onDeleted: () -> Unit,
) {
    val colors = LodyTheme.colors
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

    AlertDialog(
        onDismissRequest = { if (!deleting) onDismiss() },
        containerColor = colors.bgOverlay,
        title = {
            Text(
                stringResource(R.string.workspace_delete_confirm_title),
                color = colors.dangerDefault,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
                Text(
                    stringResource(R.string.workspace_delete_confirm_description, workspaceName),
                    style = LodyTheme.typography.footnote,
                    color = colors.textSecondary,
                )
                if (encrypted) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(LodyRadius.md))
                            .background(colors.dangerDefault.copy(alpha = 0.08f))
                            .border(1.dp, colors.dangerDefault.copy(alpha = 0.3f), RoundedCornerShape(LodyRadius.md))
                            .padding(LodySpacing.md),
                        verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                    ) {
                        Text(
                            stringResource(R.string.workspace_delete_encrypted_loss),
                            style = LodyTheme.typography.footnote,
                            color = colors.textPrimary,
                        )
                        Text(
                            stringResource(R.string.workspace_delete_encrypted_downloaded),
                            style = LodyTheme.typography.footnote,
                            color = colors.textPrimary,
                        )
                    }
                }
                if (cancelScheduledEndMillis != null) {
                    val formatted = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(cancelScheduledEndMillis))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(LodyRadius.md))
                            .background(colors.warningDefault.copy(alpha = 0.1f))
                            .border(1.dp, colors.warningDefault.copy(alpha = 0.3f), RoundedCornerShape(LodyRadius.md))
                            .padding(LodySpacing.md),
                    ) {
                        Text(
                            stringResource(R.string.workspace_delete_canceling_warning, formatted),
                            style = LodyTheme.typography.footnote,
                            color = colors.textPrimary,
                        )
                    }
                }
                Text(
                    stringResource(R.string.workspace_delete_type_to_confirm, workspaceName),
                    style = LodyTheme.typography.footnote,
                    color = colors.textPrimary,
                )
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it.take(160); failure = null },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !deleting,
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.workspace_delete_input_placeholder)) },
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                )
                failure?.let { error ->
                    val message = when {
                        error.isDeletionInProgress -> stringResource(R.string.workspace_delete_in_progress)
                        error.isActiveSubscription -> stringResource(R.string.workspace_delete_blocked_message)
                        else -> stringResource(R.string.workspace_delete_failed)
                    }
                    Text(message, style = LodyTheme.typography.footnote, color = colors.dangerDefault)
                }
            }
        },
        confirmButton = {
            LodyTextButton(enabled = matches && !deleting, onClick = { submit() }) {
                Text(
                    stringResource(
                        if (deleting) R.string.workspace_delete_deleting else R.string.workspace_delete_confirm_button,
                    ),
                    color = if (matches && !deleting) colors.dangerDefault else colors.textTertiary,
                )
            }
        },
        dismissButton = {
            LodyTextButton(onClick = onDismiss, enabled = !deleting) {
                Text(stringResource(R.string.settings_agent_cancel))
            }
        },
    )
}
