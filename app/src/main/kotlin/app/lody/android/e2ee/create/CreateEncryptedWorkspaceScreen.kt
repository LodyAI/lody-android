package app.lody.android.e2ee.create

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.auth.AccountController
import app.lody.android.auth.Workspace
import app.lody.android.cloud.WorkspaceBilling
import app.lody.android.designsystem.LodyFormActionRow
import app.lody.android.designsystem.LodyFormDivider
import app.lody.android.designsystem.LodyFormNotice
import app.lody.android.designsystem.LodyFormSection
import app.lody.android.designsystem.LodyFormTextField
import app.lody.android.designsystem.LodyGlassCapsuleButton
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyNoticeTone
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.e2ee.AndroidPasskeyBridge
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.recovery.AndroidRecoveryPasskeyClient
import app.lody.android.e2ee.recovery.MaskedPasswordField
import app.lody.android.e2ee.recovery.RecoverySegmentedStrip
import app.lody.android.e2ee.settings.E2eeGlassConfirmDialog
import app.lody.android.e2ee.settings.E2eeGlassPage
import app.lody.android.e2ee.settings.E2eeSecureWindowEffect
import app.lody.android.e2ee.settings.NfcPasswordValidator
import app.lody.android.e2ee.settings.PasswordValidationResult
import app.lody.android.e2ee.settings.e2eeErrorMessage
import app.lody.android.runtime.rust.RecoveryBackupSupport
import kotlinx.coroutines.launch

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findHostActivity()
    else -> null
}

/**
 * Multi-step wizard for creating an end-to-end encrypted workspace on Android.
 * Enforces exporting the first recovery file (via SAF without temp files) or setting up
 * a Recovery Vault unlock method + explicit confirmation before completion. Shows only a notice
 * while [RecoveryBackupSupport] is off.
 */
@Composable
internal fun CreateEncryptedWorkspaceScreen(
    e2eeStore: E2eeSessionStore?,
    passkeyBridge: AndroidPasskeyBridge?,
    userId: String?,
    userDisplayName: String,
    accountController: AccountController? = null,
    workspaceBilling: WorkspaceBilling? = null,
    onSelectWorkspace: ((Workspace) -> Unit)? = null,
    onBackBlockedChange: (Boolean) -> Unit = {},
    onCreated: (Workspace) -> Unit = {},
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val tasks = rememberCoroutineScope()
    val colors = LodyTheme.colors

    E2eeSecureWindowEffect()

    val backupAvailable = RecoveryBackupSupport.isAvailable
    if (e2eeStore == null || userId.isNullOrBlank() || !backupAvailable) {
        E2eeGlassPage(title = stringResource(R.string.e2ee_create_workspace_title), onBack = onBack) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = LodyLayout.screenPaddingX)) {
                LodyFormNotice(
                    lines = listOf(
                        stringResource(
                            if (backupAvailable) {
                                R.string.e2ee_error_runtime_unavailable
                            } else {
                                R.string.e2ee_create_unavailable_message
                            },
                        ),
                    ),
                    tone = LodyNoticeTone.Warning,
                )
            }
        }
        return
    }

    val passkeyClient = remember(passkeyBridge, context) {
        passkeyBridge?.let { bridge -> AndroidRecoveryPasskeyClient(bridge) { context.findHostActivity() } }
    }
    val stateHolder = remember(e2eeStore, userId, passkeyClient) {
        CreateEncryptedWorkspaceStateHolder(
            store = e2eeStore,
            userId = userId,
            userDisplayName = userDisplayName,
            passkeyClient = passkeyClient,
            accountController = accountController,
            workspaceBilling = workspaceBilling,
            onSelectWorkspace = onSelectWorkspace,
        )
    }

    var workspaceName by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var showLeaveGateConfirm by remember { mutableStateOf(false) }

    val defaultFileName = stringResource(R.string.e2ee_recovery_file_default_name)
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        if (uri != null) {
            tasks.launch {
                stateHolder.exportRecoveryFileToUri(context.contentResolver, uri)
            }
        }
    }

    LaunchedEffect(stateHolder) {
        stateHolder.loadAvailability()
    }

    val blockNavigation = stateHolder.busy || stateHolder.step == CreateEncryptedStep.MANDATORY_RECOVERY_GATE
    LaunchedEffect(blockNavigation) {
        onBackBlockedChange(blockNavigation)
    }

    DisposableEffect(stateHolder) {
        onDispose {
            onBackBlockedChange(false)
            password = ""
            confirmPassword = ""
            stateHolder.clearSensitiveBuffers()
        }
    }

    val requestBack: () -> Unit = {
        when {
            stateHolder.busy -> Unit
            stateHolder.step == CreateEncryptedStep.MANDATORY_RECOVERY_GATE -> showLeaveGateConfirm = true
            else -> {
                password = ""
                confirmPassword = ""
                stateHolder.clearSensitiveBuffers()
                onBack()
            }
        }
    }

    BackHandler(enabled = blockNavigation) {
        if (!stateHolder.busy && stateHolder.step == CreateEncryptedStep.MANDATORY_RECOVERY_GATE) {
            showLeaveGateConfirm = true
        }
    }

    val limit = stateHolder.availability?.takeIf { !it.canCreateFree }

    E2eeGlassPage(
        title = stringResource(R.string.e2ee_create_workspace_title),
        onBack = requestBack,
        backEnabled = !stateHolder.busy,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = LodyLayout.screenPaddingX),
            verticalArrangement = Arrangement.spacedBy(LodyLayout.sectionGap),
        ) {
            if (limit != null && stateHolder.step == CreateEncryptedStep.CONFIGURE_WORKSPACE) {
                Column(
                    Modifier.fillMaxWidth().padding(top = LodySpacing.xxl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
                ) {
                    Box(
                        Modifier.size(64.dp).clip(CircleShape).background(colors.warningSubtle),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(LodyIcons.Lock, null, tint = colors.warningOnSubtle, modifier = Modifier.size(LodyIconSize.xl))
                    }
                    Text("${limit.current} / ${limit.limit}", style = LodyTheme.typography.title, color = colors.textPrimary)
                    Text(
                        stringResource(R.string.workspace_create_free_limit_reached, limit.current, limit.limit),
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                        textAlign = TextAlign.Center,
                    )
                    LodyGlassCapsuleButton(stringResource(R.string.preview_ok), onBack, Modifier.fillMaxWidth())
                }
                return@Column
            }

            if (stateHolder.prfFallbackNotice) {
                LodyFormNotice(
                    lines = listOf(stringResource(R.string.e2ee_recovery_prf_unavailable_message)),
                    tone = LodyNoticeTone.Warning,
                )
                LodyGlassCapsuleButton(
                    text = stringResource(R.string.e2ee_recovery_fallback_to_file),
                    onClick = { stateHolder.switchToRecoveryFileFallback() },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            stateHolder.errorCode?.takeIf { !stateHolder.prfFallbackNotice }?.let { code ->
                LodyFormNotice(listOf(e2eeErrorMessage(code)), LodyNoticeTone.Danger)
            }

            when (stateHolder.step) {
                CreateEncryptedStep.CONFIGURE_WORKSPACE -> {
                    LodyFormNotice(
                        lines = listOf(stringResource(R.string.e2ee_create_workspace_intro)),
                        tone = LodyNoticeTone.Warning,
                    )
                    LodyFormSection(header = stringResource(R.string.e2ee_create_workspace_name_header)) {
                        LodyFormTextField(
                            value = if (stateHolder.createdWorkspaceId != null) stateHolder.createdWorkspaceName else workspaceName,
                            onValueChange = { if (stateHolder.createdWorkspaceId == null) workspaceName = it.take(120) },
                            placeholder = stringResource(R.string.workspace_create_name_placeholder),
                            enabled = !stateHolder.busy && stateHolder.createdWorkspaceId == null,
                            autoFocus = stateHolder.createdWorkspaceId == null,
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.Words,
                                imeAction = ImeAction.Next,
                            ),
                        )
                    }

                    Text(
                        stringResource(R.string.e2ee_create_vault_mode_header),
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                    )
                    RecoverySegmentedStrip(
                        options = listOf(
                            InitialVaultSetupMode.RECOVERY_FILE to stringResource(R.string.e2ee_recovery_method_file),
                            InitialVaultSetupMode.PASSKEY_PRF to stringResource(R.string.e2ee_recovery_method_passkey),
                            InitialVaultSetupMode.PASSWORD to stringResource(R.string.e2ee_recovery_method_password),
                        ),
                        selected = stateHolder.vaultMode,
                        enabled = !stateHolder.busy,
                        onSelect = { stateHolder.vaultMode = it },
                    )

                    if (stateHolder.vaultMode == InitialVaultSetupMode.PASSWORD) {
                        val validation = NfcPasswordValidator.validate(password)
                        val matches = password.isNotEmpty() && password == confirmPassword
                        LodyFormSection(
                            header = stringResource(R.string.e2ee_recovery_method_password),
                            footer = when (validation) {
                                PasswordValidationResult.Empty -> stringResource(
                                    R.string.e2ee_recovery_password_requirement,
                                    NfcPasswordValidator.MIN_LENGTH,
                                )
                                is PasswordValidationResult.TooShort -> stringResource(
                                    R.string.e2ee_recovery_password_too_short,
                                    validation.normalizedLength,
                                    validation.requiredLength,
                                )
                                PasswordValidationResult.Valid -> stringResource(R.string.e2ee_recovery_password_ready)
                            },
                        ) {
                            MaskedPasswordField(
                                value = password,
                                onValueChange = { password = it },
                                placeholder = stringResource(R.string.e2ee_recovery_password_placeholder),
                                enabled = !stateHolder.busy,
                            )
                            LodyFormDivider()
                            MaskedPasswordField(
                                value = confirmPassword,
                                onValueChange = { confirmPassword = it },
                                placeholder = stringResource(R.string.e2ee_recovery_password_confirm_placeholder),
                                enabled = !stateHolder.busy,
                                imeAction = ImeAction.Done,
                            )
                        }
                        if (confirmPassword.isNotEmpty() && !matches) {
                            LodyFormNotice(
                                lines = listOf(stringResource(R.string.e2ee_recovery_password_mismatch)),
                                tone = LodyNoticeTone.Warning,
                            )
                        }
                    }

                    val effectiveWorkspaceName = if (stateHolder.createdWorkspaceId != null) {
                        stateHolder.createdWorkspaceName
                    } else {
                        workspaceName
                    }
                    val passwordReady = stateHolder.vaultMode != InitialVaultSetupMode.PASSWORD ||
                        (NfcPasswordValidator.validate(password) is PasswordValidationResult.Valid && password == confirmPassword)
                    val canCreate = effectiveWorkspaceName.trim().isNotEmpty() && passwordReady && !stateHolder.busy

                    LodyGlassCapsuleButton(
                        text = stringResource(
                            if (stateHolder.busy) R.string.workspace_create_submitting
                            else R.string.e2ee_create_workspace_submit,
                        ),
                        onClick = {
                            val pw = password
                            password = ""
                            confirmPassword = ""
                            tasks.launch {
                                stateHolder.createWorkspaceAndVault(effectiveWorkspaceName, pw)
                            }
                        },
                        enabled = canCreate,
                        loading = stateHolder.busy,
                        modifier = Modifier.fillMaxWidth().testTag("create-encrypted-submit"),
                    )
                }

                CreateEncryptedStep.MANDATORY_RECOVERY_GATE, CreateEncryptedStep.COMPLETED -> {
                    LodyFormNotice(
                        lines = listOf(stringResource(R.string.e2ee_create_backup_gate_notice)),
                        tone = LodyNoticeTone.Warning,
                    )
                    LodyFormSection(header = stateHolder.createdWorkspaceName) {
                        if (stateHolder.hasPendingRecoveryFile && !stateHolder.recoveryFileExported) {
                            LodyFormActionRow(
                                title = stringResource(R.string.e2ee_recovery_export_file_action),
                                icon = LodyIcons.Download,
                                enabled = !stateHolder.busy && stateHolder.hasPendingRecoveryFile,
                                onClick = {
                                    if (stateHolder.hasPendingRecoveryFile) {
                                        exportLauncher.launch(defaultFileName)
                                    }
                                },
                                modifier = Modifier.testTag("create-encrypted-export-file"),
                            )
                        } else {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                            ) {
                                Icon(
                                    LodyIcons.StateDone,
                                    null,
                                    Modifier.size(LodyIconSize.md),
                                    tint = colors.successDefault,
                                )
                                Text(
                                    stringResource(
                                        if (stateHolder.recoveryFileExported) {
                                            R.string.e2ee_create_recovery_exported_status
                                        } else {
                                            R.string.e2ee_create_vault_method_ready_status
                                        },
                                    ),
                                    style = LodyTheme.typography.body,
                                    color = colors.textPrimary,
                                )
                            }
                        }
                    }

                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(enabled = stateHolder.hasSatisfiedBackupRequirement && !stateHolder.busy) {
                                stateHolder.backupConfirmed = !stateHolder.backupConfirmed
                            }
                            .padding(vertical = LodySpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    ) {
                        Checkbox(
                            checked = stateHolder.backupConfirmed,
                            onCheckedChange = { stateHolder.backupConfirmed = it },
                            enabled = stateHolder.hasSatisfiedBackupRequirement && !stateHolder.busy,
                            modifier = Modifier.testTag("create-encrypted-confirm-checkbox"),
                        )
                        Text(
                            stringResource(R.string.e2ee_create_backup_confirm_checkbox),
                            style = LodyTheme.typography.footnote,
                            color = colors.textPrimary,
                        )
                    }

                    LodyGlassCapsuleButton(
                        text = stringResource(R.string.e2ee_create_finish_cta),
                        onClick = {
                            tasks.launch {
                                val created = stateHolder.finishWizard()
                                if (created != null) {
                                    onCreated(created)
                                    onBack()
                                }
                            }
                        },
                        enabled = stateHolder.canCompleteWizard,
                        loading = stateHolder.busy,
                        modifier = Modifier.fillMaxWidth().testTag("create-encrypted-finish"),
                    )
                }
            }
        }
    }

    if (showLeaveGateConfirm) {
        E2eeGlassConfirmDialog(
            title = stringResource(R.string.e2ee_create_leave_title),
            message = stringResource(R.string.e2ee_create_leave_message),
            confirmLabel = stringResource(R.string.e2ee_create_leave_confirm),
            dismissLabel = stringResource(R.string.e2ee_create_stay_action),
            destructive = true,
            loading = stateHolder.busy,
            confirmTag = "create-encrypted-leave-confirm",
            dismissTag = "create-encrypted-leave-stay",
            onDismiss = { showLeaveGateConfirm = false },
            onConfirm = {
                tasks.launch {
                    val adopted = stateHolder.adoptCreatedWorkspaceForEarlyExit()
                    showLeaveGateConfirm = false
                    if (adopted != null) {
                        onCreated(adopted)
                    }
                    onBack()
                }
            },
        )
    }
}
