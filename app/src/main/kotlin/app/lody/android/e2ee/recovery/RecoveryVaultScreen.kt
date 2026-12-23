package app.lody.android.e2ee.recovery

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import app.lody.android.R
import app.lody.android.designsystem.LodyFormActionRow
import app.lody.android.designsystem.LodyFormDivider
import app.lody.android.designsystem.LodyFormNotice
import app.lody.android.designsystem.LodyFormSection
import app.lody.android.designsystem.LodyFormTextField
import app.lody.android.designsystem.LodyGlassButtonRole
import app.lody.android.designsystem.LodyGlassCapsuleButton
import app.lody.android.designsystem.LodyGlassFormSheet
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyNoticeTone
import app.lody.android.designsystem.LodyOpacity
import app.lody.android.designsystem.LodyRoundGlassButton
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyFloatingCapsule
import app.lody.android.designsystem.lodyFloatingSelection
import app.lody.android.e2ee.AndroidPasskeyBridge
import app.lody.android.e2ee.E2eeRecoveryState
import app.lody.android.e2ee.E2eeRecoveryVaultSummary
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.settings.E2eeExtendedGateway
import app.lody.android.e2ee.settings.E2eeGlassConfirmDialog
import app.lody.android.e2ee.settings.E2eeGlassPage
import app.lody.android.e2ee.settings.E2eePasskeyVaultItem
import app.lody.android.e2ee.settings.E2eeSecureWindowEffect
import app.lody.android.e2ee.settings.E2eeSecurityEventItem
import app.lody.android.e2ee.settings.NfcPasswordValidator
import app.lody.android.e2ee.settings.PasswordValidationResult
import app.lody.android.e2ee.settings.e2eeErrorMessage
import app.lody.android.e2ee.settings.localizedSummary
import app.lody.android.runtime.rust.RecoveryBackupSupport
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Recovery Vault settings & unlock surface:
 * - Setup & unlock with Passkey PRF (smooth fallback to recovery file when PRF is unsupported)
 * - Setup & unlock with NFC-normalized >= 12-character password
 * - SAF recovery file export/import (`CreateDocument` / `OpenDocument`) with zero unencrypted temp files
 * - Passkey credential list with add/remove and `LastMethod` protection
 * - Security audit event log
 *
 * Shows only a notice while [RecoveryBackupSupport] is off.
 */
@Composable
internal fun RecoveryVaultScreen(
    e2eeStore: E2eeSessionStore?,
    passkeyBridge: AndroidPasskeyBridge?,
    workspaceId: String?,
    userId: String,
    userDisplayName: String,
    extendedGateway: E2eeExtendedGateway? = null,
    onBackBlockedChange: (Boolean) -> Unit = {},
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val tasks = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val colors = LodyTheme.colors

    E2eeSecureWindowEffect()

    val backupAvailable = RecoveryBackupSupport.isAvailable
    if (e2eeStore == null || !backupAvailable) {
        E2eeGlassPage(title = stringResource(R.string.e2ee_recovery_vault_title), onBack = onBack) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = LodyLayout.screenPaddingX)) {
                LodyFormNotice(
                    lines = listOf(
                        stringResource(
                            if (backupAvailable) {
                                R.string.e2ee_error_runtime_unavailable
                            } else {
                                R.string.e2ee_recovery_unavailable_message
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
        passkeyBridge?.let { bridge ->
            AndroidRecoveryPasskeyClient(bridge) { context.findActivity() }
        }
    }
    val stateHolder = remember(e2eeStore, workspaceId, userId, passkeyClient) {
        RecoveryVaultStateHolder(
            store = e2eeStore,
            workspaceId = workspaceId,
            userId = userId,
            userDisplayName = userDisplayName,
            extendedGatewayProvider = { extendedGateway ?: (e2eeStore.commandGateway as? E2eeExtendedGateway) },
            passkeyClient = passkeyClient,
        )
    }

    val recoveryState by stateHolder.recoveryState.collectAsState()
    val lastGoodHolder = remember(stateHolder) {
        object {
            var state: E2eeRecoveryState? = null
        }
    }
    if (recoveryState is E2eeRecoveryState.Available || recoveryState is E2eeRecoveryState.NeedsSetup) {
        lastGoodHolder.state = recoveryState
    }
    val displayState = when (recoveryState) {
        is E2eeRecoveryState.Available,
        is E2eeRecoveryState.NeedsSetup -> recoveryState
        is E2eeRecoveryState.Failed,
        E2eeRecoveryState.CheckingVault,
        E2eeRecoveryState.Unlocking,
        E2eeRecoveryState.CreatingVault -> lastGoodHolder.state ?: recoveryState
        else -> recoveryState
    }
    var addingPasskey by remember { mutableStateOf(false) }
    var passkeyToDelete by remember { mutableStateOf<E2eePasskeyVaultItem?>(null) }
    var setupPassword by remember { mutableStateOf("") }
    var setupPasswordConfirm by remember { mutableStateOf("") }
    var unlockPassword by remember { mutableStateOf("") }

    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        if (uri != null) {
            tasks.launch {
                stateHolder.writePendingExportToUri(context.contentResolver, uri)
            }
        }
    }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            tasks.launch {
                stateHolder.unlockWithRecoveryFileUri(context.contentResolver, uri)
            }
        }
    }

    val defaultFileName = stringResource(R.string.e2ee_recovery_file_default_name)

    LaunchedEffect(stateHolder) {
        stateHolder.refresh()
    }

    DisposableEffect(stateHolder) {
        onDispose {
            setupPassword = ""
            setupPasswordConfirm = ""
            unlockPassword = ""
            stateHolder.clearSensitiveBuffers()
        }
    }

    val noticeText = when (stateHolder.statusNotice) {
        RecoveryVaultStateHolder.RecoveryNotice.VAULT_CREATED -> stringResource(R.string.e2ee_recovery_notice_created)
        RecoveryVaultStateHolder.RecoveryNotice.VAULT_UNLOCKED -> stringResource(R.string.e2ee_recovery_notice_unlocked)
        RecoveryVaultStateHolder.RecoveryNotice.RECOVERY_FILE_EXPORTED -> stringResource(R.string.e2ee_recovery_notice_exported)
        RecoveryVaultStateHolder.RecoveryNotice.PASSKEY_ADDED -> stringResource(R.string.e2ee_recovery_notice_passkey_added)
        RecoveryVaultStateHolder.RecoveryNotice.PASSKEY_REMOVED -> stringResource(R.string.e2ee_recovery_notice_passkey_removed)
        null -> null
    }
    LaunchedEffect(stateHolder.statusNotice, noticeText) {
        if (noticeText != null) {
            snackbar.showSnackbar(noticeText)
            stateHolder.dismissNotices()
        }
    }

    val busy = stateHolder.actionBusy ||
        recoveryState is E2eeRecoveryState.CheckingVault ||
        recoveryState is E2eeRecoveryState.Unlocking ||
        recoveryState is E2eeRecoveryState.CreatingVault

    LaunchedEffect(busy) {
        onBackBlockedChange(busy)
    }
    DisposableEffect(Unit) {
        onDispose { onBackBlockedChange(false) }
    }
    BackHandler(enabled = busy) { /* Wait for in-flight recovery action to settle. */ }

    E2eeGlassPage(
        title = stringResource(R.string.e2ee_recovery_vault_title),
        onBack = onBack,
        backEnabled = !busy,
        snackbarHostState = snackbar,
        trailing = {
            LodyRoundGlassButton(
                icon = LodyIcons.Refresh,
                contentDescription = stringResource(R.string.e2ee_refresh),
                onClick = { tasks.launch { stateHolder.refresh() } },
                enabled = !busy,
                fillAlpha = LodyOpacity.glassControlFill,
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = padding,
            verticalArrangement = Arrangement.spacedBy(LodyLayout.sectionGap),
        ) {
            if (busy) {
                item(key = "progress") {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            }

            if (stateHolder.prfFallbackSuggested) {
                item(key = "prf-fallback") {
                    Column(
                        Modifier.padding(horizontal = LodyLayout.screenPaddingX),
                        verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    ) {
                        LodyFormNotice(
                            lines = listOf(stringResource(R.string.e2ee_recovery_prf_unavailable_message)),
                            tone = LodyNoticeTone.Warning,
                            modifier = Modifier.testTag("recovery-prf-fallback-notice"),
                        )
                        LodyGlassCapsuleButton(
                            text = stringResource(R.string.e2ee_recovery_fallback_to_file),
                            onClick = { stateHolder.fallbackToRecoveryFileFromPrf() },
                            modifier = Modifier.fillMaxWidth().testTag("recovery-prf-fallback-button"),
                        )
                    }
                }
            }

            if (stateHolder.lastMethodBlocked) {
                item(key = "last-method-blocked") {
                    LodyFormNotice(
                        lines = listOf(stringResource(R.string.e2ee_recovery_last_method_blocked)),
                        tone = LodyNoticeTone.Warning,
                        modifier = Modifier
                            .padding(horizontal = LodyLayout.screenPaddingX)
                            .testTag("recovery-last-method-notice"),
                    )
                }
            }

            val activeFailureCode = (recoveryState as? E2eeRecoveryState.Failed)?.code
            val bannerErrorCode = when {
                stateHolder.prfFallbackSuggested || stateHolder.lastMethodBlocked -> null
                stateHolder.errorCode != null -> stateHolder.errorCode
                else -> activeFailureCode
            }
            bannerErrorCode?.let { code ->
                item(key = "error-banner") {
                    Column(
                        Modifier.padding(horizontal = LodyLayout.screenPaddingX),
                        verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    ) {
                        LodyFormNotice(
                            lines = listOf(e2eeErrorMessage(code)),
                            tone = LodyNoticeTone.Danger,
                        )
                        if (activeFailureCode != null) {
                            LodyGlassCapsuleButton(
                                text = stringResource(R.string.chat_retry),
                                onClick = { tasks.launch { stateHolder.refresh() } },
                                enabled = !busy,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("recovery-retry-button"),
                            )
                        }
                    }
                }
            }

            if (stateHolder.hasPendingExportFile) {
                item(key = "pending-export") {
                    Column(
                        Modifier.padding(horizontal = LodyLayout.screenPaddingX),
                        verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    ) {
                        LodyFormNotice(
                            lines = listOf(stringResource(R.string.e2ee_recovery_export_pending_hint)),
                            tone = LodyNoticeTone.Warning,
                        )
                        LodyGlassCapsuleButton(
                            text = stringResource(R.string.e2ee_recovery_export_file_action),
                            onClick = { createDocumentLauncher.launch(defaultFileName) },
                            modifier = Modifier.fillMaxWidth().testTag("recovery-export-saf-button"),
                        )
                    }
                }
            }

            when (val current = displayState) {
                is E2eeRecoveryState.NeedsSetup -> {
                    item(key = "setup-section") {
                        VaultSetupSection(
                            selected = stateHolder.selectedSetupMethod,
                            onSelect = { stateHolder.selectedSetupMethod = it },
                            password = setupPassword,
                            onPasswordChange = { setupPassword = it },
                            confirmPassword = setupPasswordConfirm,
                            onConfirmPasswordChange = { setupPasswordConfirm = it },
                            busy = busy,
                            onCreatePasskey = {
                                tasks.launch { stateHolder.createVaultWithPasskey() }
                            },
                            onCreatePassword = {
                                val pw = setupPassword
                                setupPassword = ""
                                setupPasswordConfirm = ""
                                tasks.launch { stateHolder.createVaultWithPassword(pw) }
                            },
                            onCreateRecoveryFile = {
                                tasks.launch { stateHolder.createVaultWithRecoveryFileOnly() }
                            },
                        )
                    }
                }

                is E2eeRecoveryState.Available -> {
                    item(key = "summary") {
                        VaultSummarySection(current.summary)
                    }
                    item(key = "unlock") {
                        VaultUnlockSection(
                            summary = current.summary,
                            selectedTab = stateHolder.selectedUnlockTab,
                            onSelectTab = { stateHolder.selectedUnlockTab = it },
                            password = unlockPassword,
                            onPasswordChange = { unlockPassword = it },
                            busy = busy,
                            onUnlockPasskey = { tasks.launch { stateHolder.unlockWithPasskey() } },
                            onUnlockPassword = {
                                val pw = unlockPassword
                                unlockPassword = ""
                                tasks.launch { stateHolder.unlockWithPassword(pw) }
                            },
                            onPickRecoveryFile = { openDocumentLauncher.launch(arrayOf("*/*")) },
                            onExportRecoveryFile = {
                                tasks.launch {
                                    if (stateHolder.prepareRecoveryFileExport()) {
                                        createDocumentLauncher.launch(defaultFileName)
                                    }
                                }
                            },
                        )
                    }
                    item(key = "passkeys") {
                        PasskeyListSection(
                            summary = current.summary,
                            passkeys = stateHolder.passkeys,
                            busy = busy,
                            onAddPasskey = { addingPasskey = true },
                            onRequestRemove = { item ->
                                if (stateHolder.canRemovePasskey(item.credentialId)) {
                                    passkeyToDelete = item
                                } else {
                                    tasks.launch { stateHolder.removePasskey(item.credentialId) }
                                }
                            },
                        )
                    }
                }

                is E2eeRecoveryState.Created,
                is E2eeRecoveryState.Completed,
                is E2eeRecoveryState.Failed,
                E2eeRecoveryState.Idle,
                E2eeRecoveryState.CheckingVault,
                E2eeRecoveryState.Unlocking,
                E2eeRecoveryState.CreatingVault -> Unit
            }

            item(key = "security-events") {
                SecurityEventsSection(
                    events = stateHolder.securityEvents,
                    loading = stateHolder.loadingDetails,
                )
            }
        }
    }

    if (addingPasskey) {
        AddPasskeySheet(
            busy = busy,
            onDismiss = { addingPasskey = false },
            onSubmit = { label ->
                addingPasskey = false
                tasks.launch { stateHolder.addPasskey(label) }
            },
        )
    }

    passkeyToDelete?.let { target ->
        E2eeGlassConfirmDialog(
            title = stringResource(R.string.e2ee_recovery_remove_passkey_title),
            message = stringResource(R.string.e2ee_recovery_remove_passkey_message, target.label),
            confirmLabel = stringResource(R.string.e2ee_remove_action),
            onDismiss = { passkeyToDelete = null },
            onConfirm = {
                passkeyToDelete = null
                tasks.launch { stateHolder.removePasskey(target.credentialId) }
            },
        )
    }
}

@Composable
private fun VaultSetupSection(
    selected: RecoverySetupMethod,
    onSelect: (RecoverySetupMethod) -> Unit,
    password: String,
    onPasswordChange: (String) -> Unit,
    confirmPassword: String,
    onConfirmPasswordChange: (String) -> Unit,
    busy: Boolean,
    onCreatePasskey: () -> Unit,
    onCreatePassword: () -> Unit,
    onCreateRecoveryFile: () -> Unit,
) {
    val colors = LodyTheme.colors
    Column(
        Modifier.padding(horizontal = LodyLayout.screenPaddingX),
        verticalArrangement = Arrangement.spacedBy(LodyLayout.sectionGap),
    ) {
        Text(
            stringResource(R.string.e2ee_recovery_setup_subtitle),
            style = LodyTheme.typography.footnote,
            color = colors.textSecondary,
        )
        RecoverySegmentedStrip(
            options = listOf(
                RecoverySetupMethod.PASSKEY_PRF to stringResource(R.string.e2ee_recovery_method_passkey),
                RecoverySetupMethod.PASSWORD to stringResource(R.string.e2ee_recovery_method_password),
                RecoverySetupMethod.RECOVERY_FILE to stringResource(R.string.e2ee_recovery_method_file),
            ),
            selected = selected,
            enabled = !busy,
            onSelect = onSelect,
        )

        when (selected) {
            RecoverySetupMethod.PASSKEY_PRF -> {
                LodyFormSection(
                    header = stringResource(R.string.e2ee_recovery_method_passkey),
                    footer = stringResource(R.string.e2ee_recovery_passkey_prf_hint),
                ) {
                    LodyFormActionRow(
                        title = stringResource(R.string.e2ee_recovery_create_passkey_cta),
                        icon = LodyIcons.Key,
                        enabled = !busy,
                        onClick = onCreatePasskey,
                    )
                }
            }

            RecoverySetupMethod.PASSWORD -> {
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
                        onValueChange = onPasswordChange,
                        placeholder = stringResource(R.string.e2ee_recovery_password_placeholder),
                        enabled = !busy,
                    )
                    LodyFormDivider()
                    MaskedPasswordField(
                        value = confirmPassword,
                        onValueChange = onConfirmPasswordChange,
                        placeholder = stringResource(R.string.e2ee_recovery_password_confirm_placeholder),
                        enabled = !busy,
                        imeAction = ImeAction.Done,
                        onDone = {
                            if (validation is PasswordValidationResult.Valid && matches) onCreatePassword()
                        },
                    )
                }
                if (confirmPassword.isNotEmpty() && !matches) {
                    LodyFormNotice(
                        lines = listOf(stringResource(R.string.e2ee_recovery_password_mismatch)),
                        tone = LodyNoticeTone.Warning,
                    )
                }
                LodyGlassCapsuleButton(
                    text = stringResource(R.string.e2ee_recovery_create_password_cta),
                    onClick = onCreatePassword,
                    enabled = !busy && validation is PasswordValidationResult.Valid && matches,
                    loading = busy,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            RecoverySetupMethod.RECOVERY_FILE -> {
                LodyFormSection(
                    header = stringResource(R.string.e2ee_recovery_method_file),
                    footer = stringResource(R.string.e2ee_recovery_file_create_hint),
                ) {
                    LodyFormActionRow(
                        title = stringResource(R.string.e2ee_recovery_create_file_cta),
                        icon = LodyIcons.Download,
                        enabled = !busy,
                        onClick = onCreateRecoveryFile,
                    )
                }
            }
        }
    }
}

@Composable
private fun VaultSummarySection(summary: E2eeRecoveryVaultSummary) {
    val colors = LodyTheme.colors
    val methods = buildList {
        if (summary.hasPasskey) add(stringResource(R.string.e2ee_recovery_method_passkey))
        if (summary.hasPassword) add(stringResource(R.string.e2ee_recovery_method_password))
        if (summary.hasRecoveryFile) add(stringResource(R.string.e2ee_recovery_method_file))
    }.joinToString(" · ")
    Column(Modifier.padding(horizontal = LodyLayout.screenPaddingX)) {
        LodyFormSection(header = stringResource(R.string.e2ee_recovery_vault_status)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
            ) {
                Icon(LodyIcons.PermissionDefault, null, Modifier.size(LodyIconSize.md), tint = colors.successDefault)
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.e2ee_recovery_vault_configured),
                        style = LodyTheme.typography.bodyEmphasis,
                        color = colors.textPrimary,
                    )
                    if (methods.isNotEmpty()) {
                        Text(methods, style = LodyTheme.typography.footnote, color = colors.textSecondary)
                    }
                }
            }
        }
    }
}

@Composable
private fun VaultUnlockSection(
    summary: E2eeRecoveryVaultSummary,
    selectedTab: RecoveryUnlockTab,
    onSelectTab: (RecoveryUnlockTab) -> Unit,
    password: String,
    onPasswordChange: (String) -> Unit,
    busy: Boolean,
    onUnlockPasskey: () -> Unit,
    onUnlockPassword: () -> Unit,
    onPickRecoveryFile: () -> Unit,
    onExportRecoveryFile: () -> Unit,
) {
    Column(
        Modifier.padding(horizontal = LodyLayout.screenPaddingX),
        verticalArrangement = Arrangement.spacedBy(LodyLayout.stackGap),
    ) {
        RecoverySegmentedStrip(
            options = listOf(
                RecoveryUnlockTab.PASSKEY_PRF to stringResource(R.string.e2ee_recovery_method_passkey),
                RecoveryUnlockTab.PASSWORD to stringResource(R.string.e2ee_recovery_method_password),
                RecoveryUnlockTab.RECOVERY_FILE to stringResource(R.string.e2ee_recovery_method_file),
            ),
            selected = selectedTab,
            enabled = !busy,
            onSelect = onSelectTab,
        )

        when (selectedTab) {
            RecoveryUnlockTab.PASSKEY_PRF -> {
                LodyFormSection(header = stringResource(R.string.e2ee_recovery_unlock_title)) {
                    LodyFormActionRow(
                        title = stringResource(R.string.e2ee_recovery_unlock_with_passkey),
                        icon = LodyIcons.Key,
                        enabled = !busy && summary.hasPasskey,
                        onClick = onUnlockPasskey,
                    )
                }
            }

            RecoveryUnlockTab.PASSWORD -> {
                LodyFormSection(header = stringResource(R.string.e2ee_recovery_unlock_title)) {
                    MaskedPasswordField(
                        value = password,
                        onValueChange = onPasswordChange,
                        placeholder = stringResource(R.string.e2ee_recovery_password_placeholder),
                        enabled = !busy,
                        imeAction = ImeAction.Done,
                        onDone = { if (password.isNotEmpty()) onUnlockPassword() },
                    )
                }
                LodyGlassCapsuleButton(
                    text = stringResource(R.string.e2ee_recovery_unlock_with_password),
                    onClick = onUnlockPassword,
                    enabled = !busy && password.isNotEmpty(),
                    loading = busy,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            RecoveryUnlockTab.RECOVERY_FILE -> {
                LodyFormSection(header = stringResource(R.string.e2ee_recovery_file_section)) {
                    LodyFormActionRow(
                        title = stringResource(R.string.e2ee_recovery_import_file_action),
                        icon = LodyIcons.File,
                        enabled = !busy,
                        onClick = onPickRecoveryFile,
                    )
                    LodyFormDivider()
                    LodyFormActionRow(
                        title = stringResource(R.string.e2ee_recovery_export_file_action),
                        icon = LodyIcons.Download,
                        enabled = !busy,
                        onClick = onExportRecoveryFile,
                    )
                }
            }
        }
    }
}

@Composable
private fun PasskeyListSection(
    summary: E2eeRecoveryVaultSummary,
    passkeys: List<E2eePasskeyVaultItem>,
    busy: Boolean,
    onAddPasskey: () -> Unit,
    onRequestRemove: (E2eePasskeyVaultItem) -> Unit,
) {
    val colors = LodyTheme.colors
    Column(Modifier.padding(horizontal = LodyLayout.screenPaddingX)) {
        LodyFormSection(
            header = stringResource(R.string.e2ee_recovery_passkeys_header),
            footer = stringResource(R.string.e2ee_recovery_last_method_hint),
        ) {
            if (passkeys.isEmpty()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md)) {
                    Text(
                        stringResource(R.string.e2ee_recovery_passkeys_empty),
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                    )
                }
            } else {
                passkeys.forEachIndexed { idx, item ->
                    if (idx > 0) LodyFormDivider()
                    val removable = RecoveryVaultPolicy.canRemovePasskey(summary, passkeys, item.credentialId)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = LodySize.controlLg)
                            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                    ) {
                        Icon(LodyIcons.Key, null, Modifier.size(LodyIconSize.md), tint = colors.textSecondary)
                        Column(Modifier.weight(1f)) {
                            Text(
                                item.label,
                                style = LodyTheme.typography.body,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            item.createdAtMs?.let { ts ->
                                Text(
                                    DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ts)),
                                    style = LodyTheme.typography.footnote,
                                    color = colors.textSecondary,
                                )
                            }
                        }
                        LodyRoundGlassButton(
                            icon = LodyIcons.Trash,
                            contentDescription = stringResource(R.string.e2ee_remove_action),
                            onClick = { onRequestRemove(item) },
                            enabled = !busy,
                            iconTint = if (removable) colors.dangerDefault else colors.textDisabled,
                            fillAlpha = LodyOpacity.glassControlFill,
                            modifier = Modifier.testTag("remove-passkey-${item.credentialId}"),
                        )
                    }
                }
            }
            LodyFormDivider()
            LodyFormActionRow(
                title = stringResource(R.string.e2ee_recovery_add_passkey_cta),
                icon = LodyIcons.Plus,
                enabled = !busy,
                onClick = onAddPasskey,
            )
        }
    }
}

@Composable
private fun SecurityEventsSection(
    events: List<E2eeSecurityEventItem>,
    loading: Boolean,
) {
    val colors = LodyTheme.colors
    Column(Modifier.padding(horizontal = LodyLayout.screenPaddingX)) {
        LodyFormSection(header = stringResource(R.string.e2ee_recovery_events_header)) {
            if (events.isEmpty()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md)) {
                    Text(
                        stringResource(
                            if (loading) R.string.settings_agent_working else R.string.e2ee_recovery_events_empty,
                        ),
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                    )
                }
            } else {
                events.forEachIndexed { idx, ev ->
                    if (idx > 0) LodyFormDivider()
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                    ) {
                        Icon(LodyIcons.History, null, Modifier.size(LodyIconSize.sm), tint = colors.textSecondary)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(LodySpacing.xxs)) {
                            Text(ev.localizedSummary(), style = LodyTheme.typography.body, color = colors.textPrimary)
                            val meta = listOfNotNull(
                                ev.actorName,
                                ev.deviceName,
                                ev.timestampMs.takeIf { it > 0L }?.let {
                                    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it))
                                },
                            ).joinToString(" · ")
                            if (meta.isNotEmpty()) {
                                Text(meta, style = LodyTheme.typography.footnote, color = colors.textSecondary)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AddPasskeySheet(
    busy: Boolean,
    onDismiss: () -> Unit,
    onSubmit: (String) -> Unit,
) {
    var label by remember { mutableStateOf("") }
    LodyGlassFormSheet(
        title = stringResource(R.string.e2ee_recovery_add_passkey_cta),
        closeLabel = stringResource(R.string.settings_agent_cancel),
        onDismiss = onDismiss,
        dismissEnabled = !busy,
    ) {
        LodyFormSection(header = stringResource(R.string.e2ee_recovery_passkey_label_header)) {
            LodyFormTextField(
                value = label,
                onValueChange = { label = it.take(64) },
                placeholder = stringResource(R.string.e2ee_recovery_passkey_label_placeholder),
                enabled = !busy,
                autoFocus = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onSubmit(label) }),
            )
        }
        LodyGlassCapsuleButton(
            text = stringResource(R.string.e2ee_recovery_add_passkey_confirm),
            onClick = { onSubmit(label) },
            enabled = !busy,
            loading = busy,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
internal fun <T> RecoverySegmentedStrip(
    options: List<Pair<T, String>>,
    selected: T,
    enabled: Boolean,
    onSelect: (T) -> Unit,
) {
    val colors = LodyTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(LodySize.touchTarget)
            .lodyFloatingCapsule(fillAlpha = LodyOpacity.glassControlFill)
            .padding(LodySpacing.xs)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        options.forEach { (option, label) ->
            val isSelected = selected == option
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .then(if (isSelected) Modifier.lodyFloatingSelection() else Modifier)
                    .clip(CircleShape)
                    .selectable(selected = isSelected, enabled = enabled, role = Role.RadioButton) { onSelect(option) },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = if (isSelected) LodyTheme.typography.label else LodyTheme.typography.footnote,
                    color = if (isSelected) colors.textPrimary else colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = LodySpacing.sm),
                )
            }
        }
    }
}

@Composable
internal fun MaskedPasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    enabled: Boolean,
    imeAction: ImeAction = ImeAction.Next,
    onDone: () -> Unit = {},
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    var revealed by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.controlLg)
            .padding(start = LodySpacing.lg, end = LodySpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            singleLine = true,
            visualTransformation = if (revealed) VisualTransformation.None else PasswordVisualTransformation(),
            textStyle = type.body.copy(color = if (enabled) colors.textPrimary else colors.textSecondary),
            cursorBrush = SolidColor(colors.accentDefault),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                autoCorrectEnabled = false,
                imeAction = imeAction,
            ),
            keyboardActions = KeyboardActions(onDone = { onDone() }),
            modifier = Modifier
                .weight(1f)
                .semantics { contentDescription = placeholder },
            decorationBox = { inner ->
                Box(Modifier.padding(vertical = LodySpacing.md), contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text(placeholder, style = type.body, color = colors.textPlaceholder, maxLines = 1)
                    inner()
                }
            },
        )
        Box(
            Modifier
                .size(LodySize.controlMd)
                .clip(CircleShape)
                .clickable(role = Role.Button) { revealed = !revealed },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (revealed) LodyIcons.EyeOff else LodyIcons.Eye,
                contentDescription = stringResource(R.string.settings_agent_toggle_visibility),
                tint = colors.textSecondary,
                modifier = Modifier.size(LodyIconSize.sm),
            )
        }
    }
}
