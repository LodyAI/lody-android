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
import androidx.compose.ui.graphics.Color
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
import app.lody.android.cloud.WorkspaceDeleteBillingGuard
import app.lody.android.designsystem.*
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * Dialog for creating a new standard workspace, matching iOS `CreateWorkspaceController` and
 * Web `MobileCreateWorkspaceSheet` (availability check, free-limit guard, duplicate-submit fence).
 */
@Composable
internal fun CreateWorkspaceDialog(
    userId: String?,
    service: WorkspaceManagementService?,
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
    var errorCode by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(userId, service) {
        availability = service.creationAvailability(userId)
    }

    val blockedByLimit = availability?.canCreateFree == false
    val trimmed = name.trim()
    val canSubmit = !submitting && !blockedByLimit && trimmed.isNotEmpty()

    fun submit() {
        if (!canSubmit) return
        submitting = true
        errorCode = null
        tasks.launch {
            try {
                val created = service.createWorkspace(userId, trimmed)
                onCreated(created)
                onDismiss()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: WorkspaceManagementFailure) {
                errorCode = failure.code
            } catch (_: Exception) {
                errorCode = "request_failed"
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
                        onValueChange = { name = it.take(120); errorCode = null },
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
                if (errorCode != null) {
                    val message = if (errorCode!!.contains("limit")) {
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
 * with billing guard and type-to-confirm protection.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WorkspaceGeneralScreen(
    service: WorkspaceManagementService?,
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
    LaunchedEffect(activeWorkspaceId, scope) {
        if (scope == null || workspace == null || (initialWorkspaceId != null && activeWorkspaceId != initialWorkspaceId)) {
            onBack()
        }
    }
    if (scope == null || workspace == null) return

    val encrypted = workspace.contentMode == WorkspaceContentMode.E2EE
    var role by remember(scope) { mutableStateOf<WorkspaceGeneralRole?>(null) }
    var deleteGuard by remember(scope) { mutableStateOf<WorkspaceDeleteBillingGuard?>(null) }
    var draftName by remember(scope, workspace.name) { mutableStateOf(workspace.name) }
    var displayedImage by remember(scope, workspace.image) { mutableStateOf(workspace.image) }
    var savingName by remember { mutableStateOf(false) }
    var uploadingIcon by remember { mutableStateOf(false) }
    var showBlockedDelete by remember { mutableStateOf(false) }
    var showConfirmDelete by remember { mutableStateOf(false) }

    val renameFailedMsg = stringResource(R.string.workspace_edit_rename_failed)
    val renameSavedMsg = stringResource(R.string.workspace_edit_saved)
    val iconFailedMsg = stringResource(R.string.workspace_edit_icon_upload_failed)
    val iconInvalidMsg = stringResource(R.string.workspace_edit_invalid_icon)
    val deletedMsg = stringResource(R.string.workspace_delete_success)

    LaunchedEffect(service, scope) {
        if (service == null) return@LaunchedEffect
        val resolved = service.role(scope)
        role = resolved
        if (resolved?.canDelete == true) {
            deleteGuard = service.deleteBillingGuard(scope)
        }
    }

    val busy = savingName || uploadingIcon
    val canEdit = role?.canEdit == true
    val trimmedName = draftName.trim()
    val canSaveName = !busy && canEdit && trimmedName.isNotEmpty() && trimmedName != workspace.name

    fun saveName() {
        val svc = service ?: return
        if (!canSaveName) return
        savingName = true
        tasks.launch {
            try {
                svc.renameWorkspace(scope, trimmedName)
                snackbar.showSnackbar(renameSavedMsg)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                snackbar.showSnackbar(renameFailedMsg)
            } finally {
                savingName = false
            }
        }
    }

    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val svc = service ?: return@rememberLauncherForActivityResult
        if (uri == null || busy || !canEdit) return@rememberLauncherForActivityResult
        uploadingIcon = true
        tasks.launch {
            try {
                val bytes = WorkspaceIconCodec.encodeJpeg(context.contentResolver, uri)
                val nextUrl = svc.uploadWorkspaceIcon(scope, bytes)
                displayedImage = nextUrl
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: WorkspaceManagementFailure) {
                snackbar.showSnackbar(if (failure.code == "invalid_icon") iconInvalidMsg else iconFailedMsg)
            } catch (_: Exception) {
                snackbar.showSnackbar(iconFailedMsg)
            } finally {
                uploadingIcon = false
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
                            displayedImage,
                            draftName.trim().ifEmpty { workspace.name }.take(1).uppercase().ifEmpty { "?" },
                            96.dp,
                        )
                        if (uploadingIcon) {
                            Box(
                                Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.4f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(
                                    Modifier.size(28.dp),
                                    color = Color.White,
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
                                if (role == WorkspaceGeneralRole.MEMBER) {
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

            if (role?.canDelete == true) {
                item(key = "danger") {
                    Spacer(Modifier.height(LodySpacing.lg))
                    SettingsGroup(stringResource(R.string.workspace_delete_section)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = LodySize.controlLg)
                                .clickable(enabled = !busy) {
                                    if (deleteGuard is WorkspaceDeleteBillingGuard.ActiveSubscription) {
                                        showBlockedDelete = true
                                    } else {
                                        showConfirmDelete = true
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

    if (showConfirmDelete && service != null) {
        DeleteWorkspaceConfirmDialog(
            workspaceName = workspace.name,
            encrypted = encrypted,
            billingGuard = deleteGuard,
            onDismiss = { showConfirmDelete = false },
            onConfirm = { service.deleteWorkspace(scope, encrypted) },
            onDeleted = {
                showConfirmDelete = false
                Toast.makeText(context, deletedMsg, Toast.LENGTH_SHORT).show()
                onBack()
            },
        )
    }
}

@Composable
internal fun DeleteWorkspaceConfirmDialog(
    workspaceName: String,
    encrypted: Boolean,
    billingGuard: WorkspaceDeleteBillingGuard?,
    onDismiss: () -> Unit,
    onConfirm: suspend () -> Unit,
    onDeleted: () -> Unit,
) {
    val colors = LodyTheme.colors
    val tasks = rememberCoroutineScope()
    var typed by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf(false) }
    var errorCode by remember { mutableStateOf<String?>(null) }
    val matches = typed == workspaceName

    fun submit() {
        if (deleting || !matches) return
        deleting = true
        errorCode = null
        tasks.launch {
            try {
                onConfirm()
                onDeleted()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: WorkspaceManagementFailure) {
                errorCode = failure.code
            } catch (_: Exception) {
                errorCode = "request_failed"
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
                if (billingGuard is WorkspaceDeleteBillingGuard.CancelScheduled) {
                    val formatted = billingGuard.endDateMillis?.let {
                        DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it))
                    }.orEmpty()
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
                    onValueChange = { typed = it.take(160); errorCode = null },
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
                if (errorCode != null) {
                    val message = when {
                        errorCode!!.contains("workspace_deletion_in_progress") ->
                            stringResource(R.string.workspace_delete_in_progress)
                        errorCode!!.contains("subscription") ->
                            stringResource(R.string.workspace_delete_blocked_message)
                        else ->
                            stringResource(R.string.workspace_delete_failed)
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
