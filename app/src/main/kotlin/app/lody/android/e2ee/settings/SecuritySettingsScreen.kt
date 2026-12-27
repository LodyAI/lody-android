package app.lody.android.e2ee.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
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
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodyRoundGlassButton
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.e2ee.E2eeApprovalState
import app.lody.android.e2ee.E2eeDeviceInfo
import app.lody.android.e2ee.E2eeDevicesState
import app.lody.android.e2ee.E2eeMemberSecurityInfo
import app.lody.android.e2ee.E2eeMembersSecurityState
import app.lody.android.e2ee.E2eePendingJoinRequest
import app.lody.android.e2ee.E2eeRotationState
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.pairing.E2eeQrScannerView
import app.lody.android.e2ee.pairing.QrScanPurpose
import app.lody.android.e2ee.recovery.RecoverySegmentedStrip
import app.lody.android.runtime.rust.RecoveryBackupSupport
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * Settings › Security & Encryption overview screen:
 * - Workspace E2EE status, current epoch, and manual epoch key rotation
 * - 64-character grouped safety number display + scan/paste comparison
 * - Active devices list & revocation (with mandatory 2-stage high-risk confirmation for last personal device)
 * - Pending join request explicit approve/reject
 * - `#s=` invite link generation & revocation (ephemeral in-memory buffer, never persisted/logged)
 * - Workspace members list & removal
 * - Navigation entries for Machine Offers & Sharing and, while [RecoveryBackupSupport] is on, Recovery Vault
 */
@Composable
internal fun SecuritySettingsScreen(
    e2eeStore: E2eeSessionStore?,
    workspaceId: String?,
    workspaceName: String,
    isEncryptedWorkspace: Boolean,
    extendedGateway: E2eeExtendedGateway? = null,
    onOpenRecoveryVault: () -> Unit,
    onOpenMachineOffers: () -> Unit,
    onOpenCreateEncrypted: () -> Unit,
    onApproveNewDevice: (() -> Unit)? = null,
    onBack: () -> Unit,
) {
    val colors = LodyTheme.colors
    val context = LocalContext.current
    val tasks = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    if (e2eeStore == null || workspaceId.isNullOrBlank()) {
        E2eeGlassPage(title = stringResource(R.string.e2ee_security_title), onBack = onBack) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = LodyLayout.screenPaddingX)) {
                LodyFormNotice(listOf(stringResource(R.string.e2ee_error_runtime_unavailable)), LodyNoticeTone.Warning)
            }
        }
        return
    }

    val backupAvailable = RecoveryBackupSupport.isAvailable
    if (!isEncryptedWorkspace) {
        E2eeGlassPage(title = stringResource(R.string.e2ee_security_title), onBack = onBack) { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).padding(horizontal = LodyLayout.screenPaddingX),
                verticalArrangement = Arrangement.spacedBy(LodyLayout.sectionGap),
            ) {
                LodyFormNotice(
                    lines = listOf(
                        stringResource(
                            if (backupAvailable) {
                                R.string.e2ee_security_plaintext_workspace_hint
                            } else {
                                R.string.e2ee_gate_plaintext_message
                            },
                        ),
                    ),
                    tone = LodyNoticeTone.Warning,
                )
                if (backupAvailable) {
                    LodyFormSection {
                        LodyFormActionRow(
                            title = stringResource(R.string.e2ee_recovery_vault_title),
                            icon = LodyIcons.Key,
                            chevron = true,
                            onClick = onOpenRecoveryVault,
                        )
                        LodyFormDivider()
                        LodyFormActionRow(
                            title = stringResource(R.string.e2ee_create_workspace_title),
                            icon = LodyIcons.Lock,
                            chevron = true,
                            onClick = onOpenCreateEncrypted,
                        )
                    }
                }
            }
        }
        return
    }

    val stateHolder = remember(e2eeStore, workspaceId) {
        SecuritySettingsStateHolder(
            store = e2eeStore,
            workspaceId = workspaceId,
            extendedGatewayProvider = { extendedGateway ?: (e2eeStore.commandGateway as? E2eeExtendedGateway) },
        )
    }

    val workspaceStates by stateHolder.workspaceStates.collectAsState()
    val devicesState by stateHolder.devicesState.collectAsState()
    val membersState by stateHolder.membersState.collectAsState()
    val approvalState by stateHolder.approvalState.collectAsState()
    val rotationState by stateHolder.rotationState.collectAsState()
    val copiedMessage = stringResource(R.string.e2ee_copied)

    val wsState = workspaceStates[workspaceId]
    val currentEpoch = (rotationState as? E2eeRotationState.Completed)?.newEpoch ?: wsState?.epoch

    var showCompareSheet by remember { mutableStateOf(false) }
    var showInviteSheet by remember { mutableStateOf(false) }
    var confirmRotate by remember { mutableStateOf(false) }
    var inviteToRevoke by remember { mutableStateOf<E2eeInviteRecord?>(null) }
    var memberToRemove by remember { mutableStateOf<E2eeMemberSecurityInfo?>(null) }
    var approvalTarget by remember { mutableStateOf<Pair<E2eePendingJoinRequest, Boolean>?>(null) }
    var lastDeviceRiskChecked by remember { mutableStateOf(false) }

    LaunchedEffect(stateHolder) {
        stateHolder.refreshAll()
    }

    DisposableEffect(stateHolder) {
        onDispose {
            stateHolder.clearCreatedInvite()
        }
    }

    val noticeCopy = when (stateHolder.statusNotice) {
        SecuritySettingsNotice.SAFETY_VERIFIED -> stringResource(R.string.e2ee_security_notice_verified)
        SecuritySettingsNotice.DEVICE_REVOKED -> stringResource(R.string.e2ee_security_notice_device_revoked)
        SecuritySettingsNotice.APPROVAL_APPROVED -> stringResource(R.string.e2ee_security_notice_approved)
        SecuritySettingsNotice.APPROVAL_REJECTED -> stringResource(R.string.e2ee_security_notice_rejected)
        SecuritySettingsNotice.INVITE_CREATED -> stringResource(R.string.e2ee_security_notice_invite_created)
        SecuritySettingsNotice.INVITE_COPIED -> stringResource(R.string.e2ee_security_notice_invite_copied)
        SecuritySettingsNotice.INVITE_REVOKED -> stringResource(R.string.e2ee_security_notice_invite_revoked)
        SecuritySettingsNotice.MEMBER_REMOVED -> stringResource(R.string.e2ee_security_notice_member_removed)
        SecuritySettingsNotice.EPOCH_ROTATED -> stringResource(R.string.e2ee_security_notice_epoch_rotated)
        null -> null
    }
    LaunchedEffect(stateHolder.statusNotice, noticeCopy) {
        if (noticeCopy != null) {
            snackbar.showSnackbar(noticeCopy)
            stateHolder.dismissNotice()
        }
    }

    // Last loaded rows keep a list visible while a revoke/removal is in flight.
    var lastDevices by remember(stateHolder) { mutableStateOf<List<E2eeDeviceInfo>?>(null) }
    var lastMembers by remember(stateHolder) { mutableStateOf<List<E2eeMemberSecurityInfo>?>(null) }
    LaunchedEffect(devicesState) { (devicesState as? E2eeDevicesState.Ready)?.let { lastDevices = it.devices } }
    LaunchedEffect(membersState) { (membersState as? E2eeMembersSecurityState.Ready)?.let { lastMembers = it.members } }
    val runtimeUnavailable = SecurityDataContent.isRuntimeUnavailable(devicesState, membersState, approvalState)
    val retry: () -> Unit = { tasks.launch { stateHolder.refreshAll() } }

    val busy = stateHolder.actionBusy ||
        devicesState is E2eeDevicesState.Loading ||
        devicesState is E2eeDevicesState.Revoking ||
        membersState is E2eeMembersSecurityState.Loading ||
        membersState is E2eeMembersSecurityState.Removing ||
        approvalState is E2eeApprovalState.Loading ||
        approvalState is E2eeApprovalState.Submitting ||
        rotationState is E2eeRotationState.Rotating

    E2eeGlassPage(
        title = stringResource(R.string.e2ee_security_title),
        onBack = onBack,
        backEnabled = !busy,
        snackbarHostState = snackbar,
        trailing = {
            LodyRoundGlassButton(
                icon = LodyIcons.Refresh,
                contentDescription = stringResource(R.string.e2ee_refresh),
                onClick = { tasks.launch { stateHolder.refreshAll() } },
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
                item(key = "progress") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            }

            stateHolder.errorCode?.takeUnless { runtimeUnavailable }?.let { code ->
                item(key = "error") {
                    LodyFormNotice(
                        lines = listOf(e2eeErrorMessage(code)),
                        tone = LodyNoticeTone.Danger,
                        modifier = Modifier.padding(horizontal = LodyLayout.screenPaddingX),
                    )
                }
            }

            item(key = "overview") {
                Column(Modifier.padding(horizontal = LodyLayout.screenPaddingX)) {
                    LodyFormSection(
                        header = workspaceName,
                        // Also corrects anyone who made a vault here before: it is not a backup.
                        footer = if (backupAvailable) null else stringResource(R.string.e2ee_recovery_unavailable_message),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                        ) {
                            Icon(LodyIcons.Lock, null, Modifier.size(LodyIconSize.md), tint = colors.successDefault)
                            Column(Modifier.weight(1f)) {
                                Text(
                                    stringResource(R.string.e2ee_security_e2ee_active),
                                    style = LodyTheme.typography.bodyEmphasis,
                                    color = colors.textPrimary,
                                )
                                val epochLabel = currentEpoch?.let {
                                    stringResource(R.string.e2ee_security_epoch_label, it)
                                } ?: stringResource(R.string.e2ee_security_epoch_unknown)
                                Text(epochLabel, style = LodyTheme.typography.footnote, color = colors.textSecondary)
                            }
                        }
                        if (!runtimeUnavailable) {
                            LodyFormDivider()
                            LodyFormActionRow(
                                title = stringResource(R.string.e2ee_security_rotate_epoch),
                                icon = LodyIcons.Refresh,
                                enabled = !busy,
                                onClick = { confirmRotate = true },
                                modifier = Modifier.testTag("security-rotate-epoch"),
                            )
                        }
                        if (backupAvailable) {
                            LodyFormDivider()
                            LodyFormActionRow(
                                title = stringResource(R.string.e2ee_recovery_vault_title),
                                icon = LodyIcons.Key,
                                chevron = true,
                                onClick = onOpenRecoveryVault,
                            )
                        }
                        LodyFormDivider()
                        LodyFormActionRow(
                            title = stringResource(R.string.e2ee_machines_title),
                            icon = LodyIcons.Desktop,
                            chevron = true,
                            onClick = onOpenMachineOffers,
                        )
                        if (onApproveNewDevice != null && !runtimeUnavailable) {
                            LodyFormDivider()
                            LodyFormActionRow(
                                title = stringResource(R.string.e2ee_security_approve_new_device),
                                icon = LodyIcons.AndroidPhone,
                                chevron = true,
                                onClick = onApproveNewDevice,
                                modifier = Modifier.testTag("security-approve-new-device"),
                            )
                        }
                    }
                }
            }

            if (runtimeUnavailable) {
                // Default build: the E2EE runtime is off. Say so instead of empty device/member/
                // approval lists, which would read as "no lost device, no stranger".
                item(key = "unavailable") { SecurityUnavailableCard() }
                return@LazyColumn
            }

            item(key = "safety-number") {
                SafetyNumberSection(
                    safetyNumber = wsState?.safetyNumber,
                    verified = stateHolder.safetyNumberVerified,
                    onCopy = { code ->
                        copySensitiveText(context, code, label = "e2ee-safety-number")
                        tasks.launch { snackbar.showSnackbar(copiedMessage) }
                    },
                    onCompare = { showCompareSheet = true },
                )
            }

            stateHolder.ledgerHistory?.let { history ->
                item(key = "ledger-history") {
                    EncryptionChangeHistorySection(
                        history = history,
                        loadingFull = stateHolder.fullHistoryLoading,
                        fullHistoryError = stateHolder.fullHistoryError,
                        auditState = stateHolder.ledgerAuditState,
                        busy = busy,
                        onLoadFullHistory = { tasks.launch { stateHolder.loadFullLedgerHistory() } },
                        onVerifyEveryRecord = { tasks.launch { stateHolder.verifyEveryLedgerRecord() } },
                    )
                }
            }

            item(key = "approvals") {
                PendingApprovalsSection(
                    content = SecurityDataContent.approvals(approvalState),
                    busy = busy,
                    onRetry = retry,
                    onApprove = { req -> approvalTarget = req to true },
                    onReject = { req -> approvalTarget = req to false },
                )
            }

            item(key = "devices") {
                DevicesSection(
                    content = SecurityDataContent.devices(devicesState, lastDevices),
                    busy = busy,
                    onRetry = retry,
                    onRevoke = { device, all -> stateHolder.requestDeviceRevoke(device, all) },
                )
            }

            item(key = "invites") {
                InvitesSection(
                    invites = stateHolder.pendingInvites,
                    busy = busy,
                    onCreateInvite = { showInviteSheet = true },
                    onRevokeInvite = { inviteToRevoke = it },
                )
            }

            item(key = "members") {
                MembersSecuritySection(
                    content = SecurityDataContent.members(membersState, lastMembers),
                    busy = busy,
                    onRetry = retry,
                    onRemoveMember = { memberToRemove = it },
                )
            }
        }
    }

    if (showCompareSheet) {
        SafetyNumberCompareSheet(
            localSafetyNumber = wsState?.safetyNumber,
            busy = busy,
            onDismiss = { showCompareSheet = false },
            onMarkVerified = { entered ->
                showCompareSheet = false
                tasks.launch { stateHolder.markSafetyNumberVerified(entered) }
            },
        )
    }

    if (showInviteSheet) {
        InviteLinkSheet(
            createdInvite = stateHolder.createdInvite,
            busy = busy,
            onDismiss = {
                stateHolder.clearCreatedInvite()
                showInviteSheet = false
            },
            onCreate = { role -> tasks.launch { stateHolder.createInviteLink(role) } },
            onCopy = {
                stateHolder.copyAndClearInviteLink { link ->
                    copySensitiveText(context, link, label = "e2ee-invite-link")
                }
                showInviteSheet = false
            },
        )
    }

    if (confirmRotate) {
        E2eeGlassConfirmDialog(
            title = stringResource(R.string.e2ee_security_rotate_epoch_title),
            message = stringResource(R.string.e2ee_security_rotate_epoch_message),
            confirmLabel = stringResource(R.string.e2ee_security_rotate_epoch_confirm),
            destructive = false,
            onDismiss = { confirmRotate = false },
            onConfirm = {
                confirmRotate = false
                tasks.launch { stateHolder.rotateEpochKeys() }
            },
        )
    }

    approvalTarget?.let { (request, approve) ->
        var verifiedChecked by remember(request.requestId) { mutableStateOf(false) }
        LodyGlassFormSheet(
            title = stringResource(
                if (approve) R.string.e2ee_security_approve_device_title else R.string.e2ee_security_reject_device_title,
            ),
            closeLabel = stringResource(R.string.settings_agent_cancel),
            onDismiss = { approvalTarget = null },
            dismissEnabled = !busy,
        ) {
            Text(
                request.deviceName,
                style = LodyTheme.typography.bodyEmphasis,
                color = colors.textPrimary,
            )
            request.safetyNumber?.let { sn ->
                SafetyNumberGridCard(SafetyNumberFormatter.group(sn.filter { it.isLetterOrDigit() }))
            }
            if (approve) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { verifiedChecked = !verifiedChecked }
                        .padding(vertical = LodySpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    Checkbox(checked = verifiedChecked, onCheckedChange = { verifiedChecked = it })
                    Text(
                        stringResource(R.string.e2ee_security_approval_verified_checkbox),
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                    )
                }
            }
            LodyGlassCapsuleButton(
                text = stringResource(
                    if (approve) R.string.e2ee_security_approve_action else R.string.e2ee_security_reject_action,
                ),
                onClick = {
                    approvalTarget = null
                    tasks.launch { stateHolder.decideApproval(request, approve = approve, verified = verifiedChecked) }
                },
                role = if (approve) LodyGlassButtonRole.Primary else LodyGlassButtonRole.Destructive,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    when (val revoke = stateHolder.revokeDialogState) {
        is DeviceRevokeDialogState.StandardConfirm -> {
            E2eeGlassConfirmDialog(
                title = stringResource(R.string.e2ee_security_revoke_device_title),
                message = stringResource(R.string.e2ee_security_revoke_device_message, revoke.device.name),
                confirmLabel = stringResource(R.string.e2ee_security_revoke_action),
                onDismiss = { stateHolder.dismissRevokeDialog() },
                onConfirm = { tasks.launch { stateHolder.confirmDeviceRevoke() } },
            )
        }

        is DeviceRevokeDialogState.LastPersonalFirstWarning -> {
            E2eeGlassConfirmDialog(
                title = stringResource(R.string.e2ee_security_revoke_last_title_1),
                message = stringResource(R.string.e2ee_security_revoke_last_message_1, revoke.device.name),
                confirmLabel = stringResource(R.string.e2ee_continue),
                confirmTag = "revoke-last-step1-confirm",
                onDismiss = { stateHolder.dismissRevokeDialog() },
                onConfirm = {
                    lastDeviceRiskChecked = false
                    stateHolder.advanceLastDeviceConfirmation()
                },
            )
        }

        is DeviceRevokeDialogState.LastPersonalHighRiskFinal -> {
            LodyGlassFormSheet(
                title = stringResource(R.string.e2ee_security_revoke_last_title_2),
                closeLabel = stringResource(R.string.settings_agent_cancel),
                onDismiss = { stateHolder.dismissRevokeDialog() },
                dismissEnabled = !busy,
            ) {
                LodyFormNotice(
                    lines = listOf(stringResource(R.string.e2ee_security_revoke_last_message_2)),
                    tone = LodyNoticeTone.Danger,
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable { lastDeviceRiskChecked = !lastDeviceRiskChecked }
                        .padding(vertical = LodySpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    Checkbox(
                        checked = lastDeviceRiskChecked,
                        onCheckedChange = { lastDeviceRiskChecked = it },
                        modifier = Modifier.testTag("revoke-last-ack-checkbox"),
                    )
                    Text(
                        stringResource(R.string.e2ee_security_revoke_last_ack),
                        style = LodyTheme.typography.footnote,
                        color = colors.textPrimary,
                    )
                }
                LodyGlassCapsuleButton(
                    text = stringResource(R.string.e2ee_security_revoke_last_confirm),
                    onClick = { tasks.launch { stateHolder.confirmDeviceRevoke() } },
                    enabled = lastDeviceRiskChecked && !busy,
                    loading = busy,
                    role = LodyGlassButtonRole.Destructive,
                    modifier = Modifier.fillMaxWidth().testTag("revoke-last-final-confirm"),
                )
            }
        }

        null -> Unit
    }

    inviteToRevoke?.let { inv ->
        E2eeGlassConfirmDialog(
            title = stringResource(R.string.e2ee_security_revoke_invite_title),
            message = stringResource(R.string.e2ee_security_revoke_invite_message),
            confirmLabel = stringResource(R.string.e2ee_security_revoke_action),
            onDismiss = { inviteToRevoke = null },
            onConfirm = {
                inviteToRevoke = null
                tasks.launch { stateHolder.revokeInvite(inv.inviteId) }
            },
        )
    }

    memberToRemove?.let { member ->
        E2eeGlassConfirmDialog(
            title = stringResource(R.string.workspace_members_remove_title),
            message = stringResource(R.string.e2ee_security_remove_member_message, member.displayName),
            confirmLabel = stringResource(R.string.workspace_members_remove),
            onDismiss = { memberToRemove = null },
            onConfirm = {
                memberToRemove = null
                tasks.launch { stateHolder.removeMember(member) }
            },
        )
    }
}

@Composable
private fun SafetyNumberSection(
    safetyNumber: String?,
    verified: Boolean,
    onCopy: (String) -> Unit,
    onCompare: () -> Unit,
) {
    val colors = LodyTheme.colors
    val rows = remember(safetyNumber) { SafetyNumberFormatter.formatGroupedRows(safetyNumber) }
    Column(
        Modifier.padding(horizontal = LodyLayout.screenPaddingX),
        verticalArrangement = Arrangement.spacedBy(LodyLayout.stackGap),
    ) {
        LodyFormSection(
            header = stringResource(R.string.e2ee_security_safety_number_header),
            footer = stringResource(
                if (verified) R.string.e2ee_security_safety_verified_footer
                else R.string.e2ee_security_safety_footer,
            ),
        ) {
            if (rows.isEmpty()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md)) {
                    Text(
                        stringResource(R.string.e2ee_security_safety_unavailable),
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                    )
                }
            } else {
                SafetyNumberGridCard(rows)
                LodyFormDivider()
                LodyFormActionRow(
                    title = stringResource(R.string.e2ee_security_safety_compare_action),
                    icon = LodyIcons.Check,
                    chevron = true,
                    onClick = onCompare,
                )
                LodyFormDivider()
                LodyFormActionRow(
                    title = stringResource(R.string.e2ee_copy),
                    icon = LodyIcons.Copy,
                    onClick = { onCopy(SafetyNumberFormatter.formatGroupedString(rows)) },
                )
            }
        }
    }
}

@Composable
private fun SafetyNumberGridCard(rows: List<List<String>>) {
    val colors = LodyTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        rows.forEach { row ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                row.forEach { group ->
                    Text(
                        text = group,
                        style = LodyTheme.typography.code,
                        color = colors.textPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun SafetyNumberCompareSheet(
    localSafetyNumber: String?,
    busy: Boolean,
    onDismiss: () -> Unit,
    onMarkVerified: (String) -> Unit,
) {
    var peerInput by remember { mutableStateOf("") }
    var scanning by remember { mutableStateOf(false) }
    val comparison = remember(localSafetyNumber, peerInput) {
        SafetyNumberFormatter.compare(localSafetyNumber, peerInput)
    }

    LodyGlassFormSheet(
        title = stringResource(R.string.e2ee_security_safety_compare_title),
        closeLabel = stringResource(R.string.settings_agent_cancel),
        onDismiss = onDismiss,
        dismissEnabled = !busy,
    ) {
        if (scanning) {
            E2eeQrScannerView(
                purpose = QrScanPurpose.SafetyNumber,
                enabled = !busy,
                onCodeScanned = {
                    peerInput = it
                    scanning = false
                },
                onFallbackToManual = { scanning = false },
            )
            LodyGlassCapsuleButton(
                text = stringResource(R.string.e2ee_pairing_enter_manually),
                onClick = { scanning = false },
                modifier = Modifier.fillMaxWidth(),
            )
            return@LodyGlassFormSheet
        }
        val rows = remember(localSafetyNumber) { SafetyNumberFormatter.formatGroupedRows(localSafetyNumber) }
        if (rows.isNotEmpty()) {
            LodyFormSection(header = stringResource(R.string.e2ee_security_safety_yours)) {
                SafetyNumberGridCard(rows)
            }
        }
        LodyFormSection(header = stringResource(R.string.e2ee_security_safety_peer)) {
            LodyFormTextField(
                value = peerInput,
                onValueChange = { peerInput = it },
                placeholder = stringResource(R.string.e2ee_security_safety_input_placeholder),
                enabled = !busy,
                autoFocus = peerInput.isEmpty(),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = {
                    if (!busy && comparison is SafetyNumberComparison.Match) onMarkVerified(peerInput)
                }),
            )
            LodyFormDivider()
            LodyFormActionRow(
                title = stringResource(R.string.e2ee_scan_qr_action),
                icon = LodyIcons.Maximize,
                enabled = !busy,
                onClick = { scanning = true },
            )
        }

        when (comparison) {
            SafetyNumberComparison.Empty -> Unit
            is SafetyNumberComparison.Incomplete -> {
                Text(
                    stringResource(
                        R.string.e2ee_security_safety_incomplete,
                        comparison.enteredLength,
                        comparison.expectedLength,
                    ),
                    style = LodyTheme.typography.footnote,
                    color = LodyTheme.colors.textSecondary,
                )
            }
            is SafetyNumberComparison.Match -> {
                LodyFormNotice(
                    lines = listOf(stringResource(R.string.e2ee_security_safety_match)),
                    tone = LodyNoticeTone.Warning,
                )
            }
            SafetyNumberComparison.Mismatch -> {
                LodyFormNotice(
                    lines = listOf(stringResource(R.string.e2ee_security_safety_mismatch)),
                    tone = LodyNoticeTone.Danger,
                )
            }
        }

        LodyGlassCapsuleButton(
            text = stringResource(R.string.e2ee_security_safety_verify_cta),
            onClick = { onMarkVerified(peerInput) },
            enabled = !busy && comparison is SafetyNumberComparison.Match,
            loading = busy,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun PendingApprovalsSection(
    content: SecuritySectionContent<E2eePendingJoinRequest>,
    busy: Boolean,
    onRetry: () -> Unit,
    onApprove: (E2eePendingJoinRequest) -> Unit,
    onReject: (E2eePendingJoinRequest) -> Unit,
) {
    val colors = LodyTheme.colors
    Column(Modifier.padding(horizontal = LodyLayout.screenPaddingX)) {
        LodyFormSection(header = stringResource(R.string.e2ee_security_approvals_header)) {
            val requests = (content as? SecuritySectionContent.Loaded)?.rows
            if (requests == null) {
                SecuritySectionStatus(content, busy, onRetry, failedTag = "security-approvals-failed")
            } else if (requests.isEmpty()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md)) {
                    Text(
                        stringResource(R.string.e2ee_security_approvals_empty),
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                    )
                }
            } else {
                requests.forEachIndexed { idx, req ->
                    if (idx > 0) LodyFormDivider()
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                        verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    ) {
                        Text(req.deviceName, style = LodyTheme.typography.bodyEmphasis, color = colors.textPrimary)
                        val meta = listOfNotNull(req.platform, req.safetyNumber?.take(12)).joinToString(" · ")
                        if (meta.isNotEmpty()) {
                            Text(meta, style = LodyTheme.typography.footnote, color = colors.textSecondary)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                            LodyGlassCapsuleButton(
                                text = stringResource(R.string.e2ee_security_reject_action),
                                onClick = { onReject(req) },
                                enabled = !busy,
                                role = LodyGlassButtonRole.Destructive,
                                modifier = Modifier.weight(1f),
                            )
                            LodyGlassCapsuleButton(
                                text = stringResource(R.string.e2ee_security_approve_action),
                                onClick = { onApprove(req) },
                                enabled = !busy,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DevicesSection(
    content: SecuritySectionContent<E2eeDeviceInfo>,
    busy: Boolean,
    onRetry: () -> Unit,
    onRevoke: (E2eeDeviceInfo, List<E2eeDeviceInfo>) -> Unit,
) {
    val colors = LodyTheme.colors
    Column(Modifier.padding(horizontal = LodyLayout.screenPaddingX)) {
        LodyFormSection(header = stringResource(R.string.e2ee_security_devices_header)) {
            val devices = (content as? SecuritySectionContent.Loaded)?.rows
            if (devices == null) {
                SecuritySectionStatus(content, busy, onRetry, failedTag = "security-devices-failed")
            } else if (devices.isEmpty()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md)) {
                    Text(
                        stringResource(R.string.e2ee_security_devices_empty),
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                    )
                }
            } else {
                devices.forEachIndexed { idx, dev ->
                    if (idx > 0) LodyFormDivider()
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                    ) {
                        Icon(
                            if (dev.isMachine) LodyIcons.Desktop else LodyIcons.AndroidPhone,
                            null,
                            Modifier.size(LodyIconSize.md),
                            tint = colors.textSecondary,
                        )
                        Column(Modifier.weight(1f)) {
                            val label = if (dev.isCurrentDevice) {
                                "${dev.name} (${stringResource(R.string.workspace_members_you)})"
                            } else {
                                dev.name
                            }
                            Text(
                                label,
                                style = LodyTheme.typography.body,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val subtitle = listOfNotNull(
                                dev.platform,
                                if (dev.revoked) stringResource(R.string.e2ee_security_device_revoked_badge) else null,
                            ).joinToString(" · ")
                            if (subtitle.isNotEmpty()) {
                                Text(subtitle, style = LodyTheme.typography.footnote, color = colors.textSecondary)
                            }
                        }
                        if (!dev.revoked) {
                            LodyRoundGlassButton(
                                icon = LodyIcons.Trash,
                                contentDescription = stringResource(R.string.e2ee_security_revoke_action),
                                onClick = { onRevoke(dev, devices) },
                                enabled = !busy,
                                iconTint = colors.dangerDefault,
                                fillAlpha = LodyOpacity.glassControlFill,
                                modifier = Modifier.testTag("revoke-device-${dev.deviceId}"),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InvitesSection(
    invites: List<E2eeInviteRecord>,
    busy: Boolean,
    onCreateInvite: () -> Unit,
    onRevokeInvite: (E2eeInviteRecord) -> Unit,
) {
    val colors = LodyTheme.colors
    Column(Modifier.padding(horizontal = LodyLayout.screenPaddingX)) {
        LodyFormSection(header = stringResource(R.string.e2ee_security_invites_header)) {
            LodyFormActionRow(
                title = stringResource(R.string.e2ee_security_generate_invite),
                icon = LodyIcons.Link,
                enabled = !busy,
                onClick = onCreateInvite,
            )
            invites.forEach { invite ->
                LodyFormDivider()
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                ) {
                    Icon(LodyIcons.MailOpen, null, Modifier.size(LodyIconSize.md), tint = colors.textSecondary)
                    Column(Modifier.weight(1f)) {
                        Text(
                            invite.inviteId,
                            style = LodyTheme.typography.codeSmall,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val exp = invite.expiresAtMs?.let {
                            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it))
                        }
                        val sub = listOfNotNull(invite.role, exp).joinToString(" · ")
                        if (sub.isNotEmpty()) {
                            Text(sub, style = LodyTheme.typography.footnote, color = colors.textSecondary)
                        }
                    }
                    LodyRoundGlassButton(
                        icon = LodyIcons.Close,
                        contentDescription = stringResource(R.string.e2ee_security_revoke_action),
                        onClick = { onRevokeInvite(invite) },
                        enabled = !busy,
                        iconTint = colors.dangerDefault,
                        fillAlpha = LodyOpacity.glassControlFill,
                    )
                }
            }
        }
    }
}

@Composable
private fun InviteLinkSheet(
    createdInvite: E2eeCreatedInvite?,
    busy: Boolean,
    onDismiss: () -> Unit,
    onCreate: (String) -> Unit,
    onCopy: () -> Unit,
) {
    var role by remember { mutableStateOf("member") }
    LodyGlassFormSheet(
        title = stringResource(R.string.e2ee_security_generate_invite),
        closeLabel = stringResource(R.string.settings_agent_cancel),
        onDismiss = onDismiss,
        dismissEnabled = !busy,
    ) {
        if (createdInvite == null) {
            RecoverySegmentedStrip(
                options = listOf(
                    "member" to stringResource(R.string.workspace_members_role_member),
                    "admin" to stringResource(R.string.workspace_members_role_admin),
                ),
                selected = role,
                enabled = !busy,
                onSelect = { role = it },
            )
            LodyFormNotice(
                lines = listOf(stringResource(R.string.e2ee_security_invite_secret_hint)),
                tone = LodyNoticeTone.Warning,
            )
            LodyGlassCapsuleButton(
                text = stringResource(R.string.e2ee_security_generate_invite),
                onClick = { onCreate(role) },
                enabled = !busy,
                loading = busy,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(LodyRadius.lg))
                    .background(LodyTheme.colors.bgRaised)
                    .padding(LodySpacing.lg),
            ) {
                Text(
                    stringResource(R.string.e2ee_security_invite_ready_masked, createdInvite.inviteId),
                    style = LodyTheme.typography.body,
                    color = LodyTheme.colors.textPrimary,
                )
            }
            LodyGlassCapsuleButton(
                text = stringResource(R.string.workspace_members_copy_link),
                onClick = onCopy,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun MembersSecuritySection(
    content: SecuritySectionContent<E2eeMemberSecurityInfo>,
    busy: Boolean,
    onRetry: () -> Unit,
    onRemoveMember: (E2eeMemberSecurityInfo) -> Unit,
) {
    val colors = LodyTheme.colors
    Column(Modifier.padding(horizontal = LodyLayout.screenPaddingX)) {
        LodyFormSection(header = stringResource(R.string.workspace_members_title)) {
            val members = (content as? SecuritySectionContent.Loaded)?.rows
            if (members == null) {
                SecuritySectionStatus(content, busy, onRetry, failedTag = "security-members-failed")
            } else if (members.isEmpty()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md)) {
                    Text(
                        stringResource(R.string.e2ee_security_members_empty),
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                    )
                }
            } else {
                members.forEachIndexed { idx, m ->
                    if (idx > 0) LodyFormDivider()
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                    ) {
                        Icon(LodyIcons.User, null, Modifier.size(LodyIconSize.md), tint = colors.textSecondary)
                        Column(Modifier.weight(1f)) {
                            val title = if (m.isCurrentUser) {
                                "${m.displayName} (${stringResource(R.string.workspace_members_you)})"
                            } else {
                                m.displayName
                            }
                            Text(title, style = LodyTheme.typography.body, color = colors.textPrimary)
                            val sub = listOfNotNull(
                                m.role,
                                stringResource(R.string.e2ee_security_member_devices_count, m.deviceCount),
                                if (m.verified) stringResource(R.string.e2ee_security_verified_badge) else null,
                            ).joinToString(" · ")
                            Text(sub, style = LodyTheme.typography.footnote, color = colors.textSecondary)
                        }
                        if (!m.role.equals("owner", ignoreCase = true)) {
                            LodyRoundGlassButton(
                                icon = LodyIcons.Trash,
                                contentDescription = stringResource(R.string.workspace_members_remove),
                                onClick = { onRemoveMember(m) },
                                enabled = !busy,
                                iconTint = colors.dangerDefault,
                                fillAlpha = LodyOpacity.glassControlFill,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SecurityUnavailableCard() {
    val colors = LodyTheme.colors
    Column(Modifier.padding(horizontal = LodyLayout.screenPaddingX).testTag("security-unavailable")) {
        LodyFormSection {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
            ) {
                Icon(LodyIcons.Info, null, Modifier.size(LodyIconSize.md), tint = colors.warningDefault)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(LodySpacing.xs)) {
                    Text(
                        stringResource(R.string.e2ee_security_unavailable_title),
                        style = LodyTheme.typography.bodyEmphasis,
                        color = colors.textPrimary,
                    )
                    Text(
                        stringResource(R.string.e2ee_security_unavailable_message),
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                    )
                }
            }
        }
    }
}

/** A list that has not loaded: loading text, or a retryable error. Never the empty-list copy. */
@Composable
private fun SecuritySectionStatus(
    content: SecuritySectionContent<*>,
    busy: Boolean,
    onRetry: () -> Unit,
    failedTag: String,
) {
    val colors = LodyTheme.colors
    if (content is SecuritySectionContent.Failed) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md).testTag(failedTag),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
        ) {
            Icon(LodyIcons.StateFailed, null, Modifier.size(LodyIconSize.md), tint = colors.dangerDefault)
            Text(
                stringResource(R.string.e2ee_security_section_failed),
                style = LodyTheme.typography.footnote,
                color = colors.textSecondary,
                modifier = Modifier.weight(1f),
            )
        }
        LodyFormDivider()
        LodyFormActionRow(
            title = stringResource(R.string.e2ee_gate_action_retry),
            icon = LodyIcons.Refresh,
            enabled = !busy,
            onClick = onRetry,
            modifier = Modifier.testTag("security-section-retry"),
        )
    } else {
        Row(Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md)) {
            Text(
                stringResource(R.string.e2ee_security_section_loading),
                style = LodyTheme.typography.footnote,
                color = colors.textSecondary,
            )
        }
    }
}

@Composable
private fun EncryptionChangeHistorySection(
    history: E2eeLedgerHistorySnapshot,
    loadingFull: Boolean,
    fullHistoryError: String?,
    auditState: E2eeLedgerAuditState,
    busy: Boolean,
    onLoadFullHistory: () -> Unit,
    onVerifyEveryRecord: () -> Unit,
) {
    val colors = LodyTheme.colors
    var expanded by remember(history.workspaceId) { mutableStateOf(false) }
    val expandedRecords = remember(history.workspaceId) { mutableStateOf(emptySet<String>()) }
    val rows = remember(history) { E2eeLedgerHistory.rows(history) }
    val countText = remember(history) { E2eeLedgerHistory.toggleCountText(history) }
    val auditing = auditState is E2eeLedgerAuditState.Running

    Column(
        Modifier.padding(horizontal = LodyLayout.screenPaddingX),
        verticalArrangement = Arrangement.spacedBy(LodyLayout.stackGap),
    ) {
        LodyFormSection(header = stringResource(R.string.e2ee_history_header)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button) { expanded = !expanded }
                    .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md)
                    .testTag("security-history-toggle"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
            ) {
                Icon(LodyIcons.History, null, Modifier.size(LodyIconSize.md), tint = colors.textSecondary)
                Text(
                    stringResource(R.string.e2ee_history_toggle, countText),
                    style = LodyTheme.typography.body,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    LodyIcons.ChevronDown,
                    contentDescription = null,
                    modifier = Modifier.size(LodyIconSize.sm),
                    tint = colors.textSecondary,
                )
            }

            if (expanded) {
                rows.forEach { row ->
                    LodyFormDivider()
                    when (row) {
                        is E2eeLedgerHistoryRow.Omitted -> {
                            OmittedHistoryRow(
                                row = row,
                                loadingFull = loadingFull,
                                enabled = !busy && !auditing && !loadingFull,
                                onLoadFullHistory = onLoadFullHistory,
                            )
                        }
                        is E2eeLedgerHistoryRow.Record -> {
                            val recordKey = row.key
                            val isRowExpanded = recordKey in expandedRecords.value
                            LedgerHistoryRecordRow(
                                record = row.record,
                                expanded = isRowExpanded,
                                onToggle = {
                                    expandedRecords.value = if (isRowExpanded) {
                                        expandedRecords.value - recordKey
                                    } else {
                                        expandedRecords.value + recordKey
                                    }
                                },
                            )
                        }
                    }
                }

                if (fullHistoryError != null) {
                    LodyFormDivider()
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm)
                            .testTag("security-history-load-error"),
                    ) {
                        Text(
                            stringResource(R.string.e2ee_history_load_full_failed),
                            style = LodyTheme.typography.footnote,
                            color = colors.dangerDefault,
                        )
                    }
                }
            }

            LodyFormDivider()
            LodyFormActionRow(
                title = stringResource(R.string.e2ee_history_verify_all_button),
                icon = LodyIcons.Check,
                enabled = !busy && !auditing && !loadingFull,
                onClick = onVerifyEveryRecord,
                modifier = Modifier.testTag("security-history-verify-all"),
            )

            when (auditState) {
                E2eeLedgerAuditState.Idle -> Unit
                E2eeLedgerAuditState.Running -> {
                    LodyFormDivider()
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                is E2eeLedgerAuditState.Verified -> {
                    LodyFormDivider()
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm)
                            .testTag("security-history-audit-verified"),
                    ) {
                        Text(
                            stringResource(R.string.e2ee_history_audit_verified, auditState.total),
                            style = LodyTheme.typography.footnote,
                            color = colors.successDefault,
                        )
                    }
                }
                is E2eeLedgerAuditState.NetworkFailed -> {
                    LodyFormDivider()
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm)
                            .testTag("security-history-audit-network-failed"),
                    ) {
                        Text(
                            stringResource(R.string.e2ee_history_audit_network_failed),
                            style = LodyTheme.typography.footnote,
                            color = colors.warningDefault,
                        )
                    }
                }
                is E2eeLedgerAuditState.Mismatch -> {
                    LodyFormDivider()
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm)
                            .testTag("security-history-audit-mismatch"),
                        verticalArrangement = Arrangement.spacedBy(LodySpacing.xxs),
                    ) {
                        Text(
                            stringResource(R.string.e2ee_history_audit_mismatch),
                            style = LodyTheme.typography.footnote,
                            color = colors.dangerDefault,
                        )
                        Text(
                            auditState.code,
                            style = LodyTheme.typography.codeSmall,
                            color = colors.textSecondary,
                        )
                    }
                }
                is E2eeLedgerAuditState.Failed -> {
                    LodyFormDivider()
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm)
                            .testTag("security-history-audit-failed"),
                        verticalArrangement = Arrangement.spacedBy(LodySpacing.xxs),
                    ) {
                        Text(
                            stringResource(R.string.e2ee_history_audit_failed),
                            style = LodyTheme.typography.footnote,
                            color = colors.dangerDefault,
                        )
                        Text(
                            auditState.code,
                            style = LodyTheme.typography.codeSmall,
                            color = colors.textSecondary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OmittedHistoryRow(
    row: E2eeLedgerHistoryRow.Omitted,
    loadingFull: Boolean,
    enabled: Boolean,
    onLoadFullHistory: () -> Unit,
) {
    val colors = LodyTheme.colors
    val omittedCopy = if (row.count == 1) {
        stringResource(R.string.e2ee_history_omitted_one)
    } else {
        stringResource(R.string.e2ee_history_omitted_many, row.count)
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md)
            .testTag("security-history-omitted-${row.rangeLabel}"),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
            Text(
                row.rangeLabel,
                style = LodyTheme.typography.codeSmall,
                color = colors.textSecondary,
            )
            Text(
                omittedCopy,
                style = LodyTheme.typography.footnote,
                color = colors.textSecondary,
                modifier = Modifier.weight(1f),
            )
        }
        LodyGlassCapsuleButton(
            text = stringResource(
                if (loadingFull) R.string.e2ee_history_loading_full else R.string.e2ee_history_load_full_button,
            ),
            onClick = onLoadFullHistory,
            enabled = enabled,
            loading = loadingFull,
            modifier = Modifier.testTag("security-history-load-full"),
        )
    }
}

@Composable
private fun LedgerHistoryRecordRow(
    record: E2eeLedgerHistoryRecord,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val colors = LodyTheme.colors
    var showRaw by remember(record.hash) { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onToggle)
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md)
            .testTag("security-history-record-${record.index + 1}"),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
        ) {
            Text(
                "${record.index + 1}",
                style = LodyTheme.typography.codeSmall,
                color = colors.textSecondary,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(LodySpacing.xxs)) {
                Text(
                    record.localizedSummary(),
                    style = LodyTheme.typography.body,
                    color = colors.textPrimary,
                )
                record.approvedAtMs?.let { ts ->
                    val formatted = remember(ts) {
                        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ts))
                    }
                    Text(
                        formatted,
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                    )
                }
            }
        }

        if (expanded) {
            Spacer(Modifier.height(LodySpacing.xs))
            LedgerHistoryFieldRow(
                label = stringResource(R.string.e2ee_history_operation_label),
                value = localizedOperationName(record.operationType),
                mono = false,
            )
            record.deviceLabel?.takeIf { it.isNotBlank() }?.let { noteLabel ->
                LedgerHistoryFieldRow(
                    label = stringResource(R.string.e2ee_history_device_note_label),
                    value = noteLabel,
                    mono = false,
                )
            }
            LedgerHistoryFieldRow(
                label = stringResource(R.string.e2ee_history_hash_label),
                value = record.hash,
                mono = true,
            )
            record.fields.forEach { field ->
                LedgerHistoryFieldRow(
                    label = localizedLedgerFieldName(field.key),
                    value = when {
                        field.value.isNotEmpty() -> field.value
                        field.key == "expiresAt" -> stringResource(R.string.e2ee_history_no_expiry)
                        else -> "—"
                    },
                    mono = true,
                )
            }
            record.rawHex?.takeIf { it.isNotBlank() }?.let { raw ->
                Text(
                    stringResource(R.string.e2ee_history_raw_record),
                    style = LodyTheme.typography.footnote,
                    color = colors.accentDefault,
                    modifier = Modifier
                        .clickable(role = Role.Button) { showRaw = !showRaw }
                        .padding(vertical = LodySpacing.xxs),
                )
                if (showRaw) {
                    Text(
                        raw,
                        style = LodyTheme.typography.codeSmall,
                        color = colors.textSecondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun LedgerHistoryFieldRow(
    label: String,
    value: String,
    mono: Boolean,
) {
    val colors = LodyTheme.colors
    Column(Modifier.fillMaxWidth()) {
        Text(
            label,
            style = LodyTheme.typography.footnote,
            color = colors.textSecondary,
        )
        Text(
            value,
            style = if (mono) LodyTheme.typography.codeSmall else LodyTheme.typography.footnote,
            color = colors.textPrimary,
        )
    }
}
