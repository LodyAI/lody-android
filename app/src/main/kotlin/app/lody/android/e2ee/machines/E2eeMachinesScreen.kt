package app.lody.android.e2ee.machines

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import app.lody.android.R
import app.lody.android.designsystem.LodyFormActionRow
import app.lody.android.designsystem.LodySettingsSwitch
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
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.e2ee.E2eeDeviceInfo
import app.lody.android.e2ee.E2eeDevicesState
import app.lody.android.e2ee.E2eeMachineOffer
import app.lody.android.e2ee.E2eeMachineOfferState
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.recovery.RecoverySegmentedStrip
import app.lody.android.e2ee.settings.E2eeExtendedGateway
import app.lody.android.e2ee.settings.E2eeGlassPage
import app.lody.android.e2ee.settings.MachineSharingAccessMode
import app.lody.android.e2ee.settings.MachineSharingRule
import app.lody.android.e2ee.settings.e2eeErrorMessage
import app.lody.android.e2ee.settings.rememberQrScanLauncher
import kotlinx.coroutines.launch

/**
 * CLI Machine Offer pairing & Machine Sharing v4 policy management screen for encrypted workspaces.
 */
@Composable
internal fun E2eeMachinesScreen(
    e2eeStore: E2eeSessionStore?,
    workspaceId: String?,
    isEncryptedWorkspace: Boolean,
    extendedGateway: E2eeExtendedGateway? = null,
    onBack: () -> Unit,
) {
    val colors = LodyTheme.colors
    val tasks = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    if (e2eeStore == null || workspaceId.isNullOrBlank()) {
        E2eeGlassPage(title = stringResource(R.string.e2ee_machines_title), onBack = onBack) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = LodyLayout.screenPaddingX)) {
                LodyFormNotice(listOf(stringResource(R.string.e2ee_error_runtime_unavailable)), LodyNoticeTone.Warning)
            }
        }
        return
    }

    if (!isEncryptedWorkspace) {
        E2eeGlassPage(title = stringResource(R.string.e2ee_machines_title), onBack = onBack) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = LodyLayout.screenPaddingX)) {
                LodyFormNotice(listOf(stringResource(R.string.e2ee_machines_plaintext_hint)), LodyNoticeTone.Warning)
            }
        }
        return
    }

    val stateHolder = remember(e2eeStore, workspaceId) {
        E2eeMachinesStateHolder(
            store = e2eeStore,
            workspaceId = workspaceId,
            extendedGatewayProvider = { extendedGateway ?: (e2eeStore.commandGateway as? E2eeExtendedGateway) },
        )
    }

    val offerState by stateHolder.machineOfferState.collectAsState()
    val devicesState by stateHolder.devicesState.collectAsState()
    var offerCodeInput by remember { mutableStateOf("") }
    val qrScanner = rememberQrScanLauncher { scanned ->
        offerCodeInput = scanned
        tasks.launch { stateHolder.submitOfferCode(scanned) }
    }

    LaunchedEffect(stateHolder) {
        stateHolder.refreshAll()
    }

    val noticeText = when (stateHolder.statusNotice) {
        E2eeMachinesNotice.OFFER_APPROVED -> stringResource(R.string.e2ee_machines_notice_approved)
        E2eeMachinesNotice.OFFER_REJECTED -> stringResource(R.string.e2ee_machines_notice_rejected)
        E2eeMachinesNotice.POLICY_SAVED -> stringResource(R.string.e2ee_machines_notice_policy_saved)
        null -> null
    }
    LaunchedEffect(stateHolder.statusNotice, noticeText) {
        if (noticeText != null) {
            snackbar.showSnackbar(noticeText)
            stateHolder.dismissNotice()
        }
    }

    val busy = stateHolder.actionBusy ||
        stateHolder.loadingPolicy ||
        offerState is E2eeMachineOfferState.Loading ||
        offerState is E2eeMachineOfferState.Submitting ||
        devicesState is E2eeDevicesState.Loading

    E2eeGlassPage(
        title = stringResource(R.string.e2ee_machines_title),
        onBack = onBack,
        backEnabled = !busy,
        snackbarHostState = snackbar,
        trailing = {
            if (stateHolder.hasUnsavedPolicyChanges) {
                LodyRoundGlassButton(
                    icon = LodyIcons.Check,
                    contentDescription = stringResource(R.string.e2ee_machines_save_policy),
                    onClick = { tasks.launch { stateHolder.saveSharingPolicy() } },
                    enabled = !busy,
                    fillAlpha = LodyOpacity.glassControlFill,
                    modifier = Modifier.testTag("machines-save-policy"),
                )
            } else {
                LodyRoundGlassButton(
                    icon = LodyIcons.Refresh,
                    contentDescription = stringResource(R.string.e2ee_refresh),
                    onClick = { tasks.launch { stateHolder.refreshAll() } },
                    enabled = !busy,
                    fillAlpha = LodyOpacity.glassControlFill,
                )
            }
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

            stateHolder.errorCode?.let { code ->
                item(key = "error") {
                    LodyFormNotice(
                        lines = listOf(e2eeErrorMessage(code)),
                        tone = LodyNoticeTone.Danger,
                        modifier = Modifier.padding(horizontal = LodyLayout.screenPaddingX),
                    )
                }
            }

            item(key = "pair-offer") {
                Column(
                    Modifier.padding(horizontal = LodyLayout.screenPaddingX),
                    verticalArrangement = Arrangement.spacedBy(LodyLayout.stackGap),
                ) {
                    LodyFormSection(
                        header = stringResource(R.string.e2ee_machines_pair_offer_header),
                        footer = stringResource(R.string.e2ee_machines_pair_offer_footer),
                    ) {
                        LodyFormTextField(
                            value = offerCodeInput,
                            onValueChange = { offerCodeInput = it.take(512) },
                            placeholder = stringResource(R.string.e2ee_machines_offer_placeholder),
                            enabled = !busy,
                            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = {
                                if (offerCodeInput.isNotBlank()) {
                                    val code = offerCodeInput
                                    offerCodeInput = ""
                                    tasks.launch { stateHolder.submitOfferCode(code) }
                                }
                            }),
                        )
                        if (qrScanner.available) {
                            LodyFormDivider()
                            LodyFormActionRow(
                                title = stringResource(R.string.e2ee_scan_qr_action),
                                icon = LodyIcons.Maximize,
                                enabled = !busy,
                                onClick = { qrScanner.launch() },
                            )
                        }
                    }
                    LodyGlassCapsuleButton(
                        text = stringResource(R.string.e2ee_machines_submit_offer),
                        onClick = {
                            val code = offerCodeInput
                            offerCodeInput = ""
                            tasks.launch { stateHolder.submitOfferCode(code) }
                        },
                        enabled = !busy && offerCodeInput.isNotBlank(),
                        loading = busy,
                        modifier = Modifier.fillMaxWidth().testTag("submit-machine-offer"),
                    )
                }
            }

            item(key = "pending-offers") {
                PendingOffersSection(
                    state = offerState,
                    busy = busy,
                    onApprove = { offer -> stateHolder.requestAuthorizeOffer(offer) },
                    onReject = { offer -> tasks.launch { stateHolder.decideOffer(offer, approve = false) } },
                )
            }

            item(key = "paired-machines") {
                val machines = (devicesState as? E2eeDevicesState.Ready)
                    ?.devices
                    ?.filter { it.isMachine }
                    .orEmpty()
                PairedMachinesSection(
                    machines = machines,
                )
            }

            item(key = "sharing-policy") {
                MachineSharingPolicySection(
                    defaultAccess = stateHolder.draftDefaultAccess,
                    autoShareNewMachines = stateHolder.draftAutoShareNewMachines,
                    allowMemberCreation = stateHolder.draftAllowMemberCreation,
                    rules = stateHolder.draftMachineRules,
                    hasUnsavedChanges = stateHolder.hasUnsavedPolicyChanges,
                    busy = busy,
                    onSelectAccess = { stateHolder.updateDefaultAccess(it) },
                    onToggleAutoShare = { stateHolder.updateAutoShareNewMachines(it) },
                    onToggleMemberCreation = { stateHolder.updateAllowMemberCreation(it) },
                    onToggleRule = { id, shared, exec -> stateHolder.updateMachineRule(id, shared, exec) },
                    onSave = { tasks.launch { stateHolder.saveSharingPolicy() } },
                )
            }
        }
    }

    stateHolder.pendingAuthorizeOffer?.let { offer ->
        val hasFingerprint = !offer.fingerprint.isNullOrBlank()
        var fingerprintVerified by remember(offer.machineId) { mutableStateOf(false) }
        LodyGlassFormSheet(
            title = stringResource(R.string.e2ee_machines_authorize_title),
            closeLabel = stringResource(R.string.settings_agent_cancel),
            onDismiss = { stateHolder.dismissAuthorizeSheet() },
            dismissEnabled = !busy,
        ) {
            stateHolder.errorCode?.let { code ->
                LodyFormNotice(
                    lines = listOf(e2eeErrorMessage(code)),
                    tone = LodyNoticeTone.Danger,
                    modifier = Modifier.testTag("machine-authorize-error"),
                )
            }
            LodyFormSection(header = offer.name) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                ) {
                    Icon(LodyIcons.Desktop, null, Modifier.size(LodyIconSize.md), tint = colors.textSecondary)
                    Column(Modifier.weight(1f)) {
                        Text(offer.name, style = LodyTheme.typography.bodyEmphasis, color = colors.textPrimary)
                        offer.fingerprint?.takeIf { it.isNotBlank() }?.let { fp ->
                            Text(
                                fp,
                                style = LodyTheme.typography.codeSmall,
                                color = colors.textSecondary,
                                modifier = Modifier.testTag("machine-authorize-fingerprint"),
                            )
                        }
                    }
                }
            }
            if (hasFingerprint) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !busy) { fingerprintVerified = !fingerprintVerified }
                        .padding(vertical = LodySpacing.xs)
                        .testTag("machine-authorize-fingerprint-checkbox"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    Checkbox(
                        checked = fingerprintVerified,
                        onCheckedChange = { fingerprintVerified = it },
                        enabled = !busy,
                    )
                    Text(
                        text = stringResource(R.string.e2ee_machines_confirm_fingerprint_match),
                        style = LodyTheme.typography.footnote,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                }
            } else {
                LodyFormNotice(
                    lines = listOf(stringResource(R.string.e2ee_machines_fingerprint_missing)),
                    tone = LodyNoticeTone.Warning,
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                LodyGlassCapsuleButton(
                    text = stringResource(R.string.e2ee_security_reject_action),
                    onClick = { tasks.launch { stateHolder.decideOffer(offer, approve = false) } },
                    enabled = !busy,
                    role = LodyGlassButtonRole.Destructive,
                    modifier = Modifier.weight(1f),
                )
                LodyGlassCapsuleButton(
                    text = stringResource(R.string.e2ee_machines_authorize_action),
                    onClick = { tasks.launch { stateHolder.decideOffer(offer, approve = true) } },
                    enabled = !busy && hasFingerprint && fingerprintVerified,
                    modifier = Modifier.weight(1f).testTag("machine-authorize-confirm"),
                )
            }
        }
    }
}

@Composable
private fun PendingOffersSection(
    state: E2eeMachineOfferState,
    busy: Boolean,
    onApprove: (E2eeMachineOffer) -> Unit,
    onReject: (E2eeMachineOffer) -> Unit,
) {
    val colors = LodyTheme.colors
    val offers = (state as? E2eeMachineOfferState.Ready)?.offers.orEmpty()
    Column(Modifier.padding(horizontal = LodyLayout.screenPaddingX)) {
        LodyFormSection(header = stringResource(R.string.e2ee_machines_pending_offers_header)) {
            if (offers.isEmpty()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md)) {
                    Text(
                        stringResource(R.string.e2ee_machines_pending_offers_empty),
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                    )
                }
            } else {
                offers.forEachIndexed { idx, offer ->
                    if (idx > 0) LodyFormDivider()
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                        verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    ) {
                        Text(offer.name, style = LodyTheme.typography.bodyEmphasis, color = colors.textPrimary)
                        offer.fingerprint?.let { fp ->
                            Text(fp, style = LodyTheme.typography.codeSmall, color = colors.textSecondary)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                            LodyGlassCapsuleButton(
                                text = stringResource(R.string.e2ee_security_reject_action),
                                onClick = { onReject(offer) },
                                enabled = !busy,
                                role = LodyGlassButtonRole.Destructive,
                                modifier = Modifier.weight(1f),
                            )
                            LodyGlassCapsuleButton(
                                text = stringResource(R.string.e2ee_machines_authorize_action),
                                onClick = { onApprove(offer) },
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
private fun PairedMachinesSection(machines: List<E2eeDeviceInfo>) {
    val colors = LodyTheme.colors
    Column(Modifier.padding(horizontal = LodyLayout.screenPaddingX)) {
        LodyFormSection(header = stringResource(R.string.e2ee_machines_paired_header)) {
            if (machines.isEmpty()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md)) {
                    Text(
                        stringResource(R.string.e2ee_machines_paired_empty),
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                    )
                }
            } else {
                machines.forEachIndexed { idx, machine ->
                    if (idx > 0) LodyFormDivider()
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                    ) {
                        Icon(LodyIcons.Desktop, null, Modifier.size(LodyIconSize.md), tint = colors.textSecondary)
                        Column(Modifier.weight(1f)) {
                            Text(
                                machine.name,
                                style = LodyTheme.typography.body,
                                color = colors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sub = listOfNotNull(
                                machine.platform,
                                if (machine.revoked) stringResource(R.string.e2ee_security_device_revoked_badge) else null,
                            ).joinToString(" · ")
                            if (sub.isNotEmpty()) {
                                Text(sub, style = LodyTheme.typography.footnote, color = colors.textSecondary)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MachineSharingPolicySection(
    defaultAccess: MachineSharingAccessMode,
    autoShareNewMachines: Boolean,
    allowMemberCreation: Boolean,
    rules: List<MachineSharingRule>,
    hasUnsavedChanges: Boolean,
    busy: Boolean,
    onSelectAccess: (MachineSharingAccessMode) -> Unit,
    onToggleAutoShare: (Boolean) -> Unit,
    onToggleMemberCreation: (Boolean) -> Unit,
    onToggleRule: (String, Boolean, Boolean) -> Unit,
    onSave: () -> Unit,
) {
    val colors = LodyTheme.colors
    Column(
        Modifier.padding(horizontal = LodyLayout.screenPaddingX),
        verticalArrangement = Arrangement.spacedBy(LodyLayout.stackGap),
    ) {
        Text(
            stringResource(R.string.e2ee_machines_policy_header),
            style = LodyTheme.typography.footnote,
            color = colors.textSecondary,
        )
        RecoverySegmentedStrip(
            options = listOf(
                MachineSharingAccessMode.PRIVATE to stringResource(R.string.e2ee_machines_access_private),
                MachineSharingAccessMode.WORKSPACE_MEMBERS to stringResource(R.string.e2ee_machines_access_workspace),
                MachineSharingAccessMode.SELECTED_MACHINES to stringResource(R.string.e2ee_machines_access_selected),
            ),
            selected = defaultAccess,
            enabled = !busy,
            onSelect = onSelectAccess,
        )

        LodyFormSection(footer = stringResource(R.string.e2ee_machines_policy_v4_footer)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
            ) {
                Text(
                    stringResource(R.string.e2ee_machines_auto_share_label),
                    Modifier.weight(1f),
                    style = LodyTheme.typography.body,
                    color = colors.textPrimary,
                )
                LodySettingsSwitch(checked = autoShareNewMachines, onCheckedChange = onToggleAutoShare, enabled = !busy)
            }
            LodyFormDivider()
            Row(
                Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
            ) {
                Text(
                    stringResource(R.string.e2ee_machines_allow_member_pairing_label),
                    Modifier.weight(1f),
                    style = LodyTheme.typography.body,
                    color = colors.textPrimary,
                )
                LodySettingsSwitch(checked = allowMemberCreation, onCheckedChange = onToggleMemberCreation, enabled = !busy)
            }
            rules.forEach { rule ->
                LodyFormDivider()
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(rule.machineName, style = LodyTheme.typography.body, color = colors.textPrimary)
                        Text(
                            stringResource(
                                if (rule.sharedWithWorkspace) R.string.e2ee_machines_rule_shared
                                else R.string.e2ee_machines_rule_private,
                            ),
                            style = LodyTheme.typography.footnote,
                            color = colors.textSecondary,
                        )
                    }
                    LodySettingsSwitch(
                        checked = rule.sharedWithWorkspace,
                        onCheckedChange = { shared -> onToggleRule(rule.machineId, shared, rule.allowAgentExecution) },
                        enabled = !busy,
                    )
                }
            }
        }

        LodyGlassCapsuleButton(
            text = stringResource(R.string.e2ee_machines_save_policy),
            onClick = onSave,
            enabled = hasUnsavedChanges && !busy,
            loading = busy,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
