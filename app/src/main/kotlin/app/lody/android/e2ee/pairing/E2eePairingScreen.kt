package app.lody.android.e2ee.pairing

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.auth.Workspace
import app.lody.android.designsystem.LocalLodyBackdrop
import app.lody.android.designsystem.LocalLodyGlassPage
import app.lody.android.designsystem.LodyFormDivider
import app.lody.android.designsystem.LodyFormNotice
import app.lody.android.designsystem.LodyFormSection
import app.lody.android.designsystem.LodyFormTextField
import app.lody.android.designsystem.LodyGlassButtonRole
import app.lody.android.designsystem.LodyGlassCapsuleButton
import app.lody.android.designsystem.LodyGlassPageHeader
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyLoadingIndicator
import app.lody.android.designsystem.LodyNoticeTone
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyFloatingCapsule
import app.lody.android.designsystem.lodyFloatingSelection
import app.lody.android.e2ee.E2eePairingState
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.E2eeWorkspaceState
import app.lody.android.e2ee.E2eeWorkspaceStateKind
import app.lody.android.e2ee.gate.E2eeRedaction
import app.lody.android.e2ee.settings.E2eeSecureWindowEffect
import app.lody.android.e2ee.settings.copySensitiveText
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class E2eePairingRole {
    Requester,
    Approver,
}

private enum class ApproverEntryMode {
    ScanQr,
    ManualCode,
}

/**
 * Full-screen pushed E2EE Device Pairing screen supporting both:
 * - **Requester**: 28-char Crockford code + sensitive-marked Copy + QR code + auto-discovery status.
 * - **Approver**: CameraX QR scanner (smooth fallback on denied permission) + manual entry + safety number confirmation + multi-workspace approval checkboxes.
 */
@Composable
internal fun E2eePairingScreen(
    store: E2eeSessionStore,
    workspaceId: String,
    workspaces: List<Workspace>,
    initialRole: E2eePairingRole,
    initialPairingCode: String? = null,
    onBusyChange: (Boolean) -> Unit = {},
    onBack: () -> Unit,
    onCompleted: (workspaceId: String) -> Unit = { onBack() },
) {
    val colors = LodyTheme.colors
    val tasks = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    E2eeSecureWindowEffect()

    // Pairing secrets & role live in memory only (`remember`, never `rememberSaveable`).
    var role by remember(workspaceId, initialRole) { mutableStateOf(initialRole) }
    val pairingState by store.pairingState.collectAsState()
    val workspaceStates by store.states.collectAsState()
    val currentWsState = workspaceStates[workspaceId]

    val approverController = remember(store) { E2eePairingApproverController(store) }
    val approverStep by approverController.step.collectAsState()

    LaunchedEffect(initialPairingCode) {
        if (!initialPairingCode.isNullOrBlank()) {
            role = E2eePairingRole.Approver
            approverController.applyDeepLinkCode(initialPairingCode)
        }
    }

    DisposableEffect(store, workspaceId) {
        onDispose {
            approverController.clearSensitiveState()
            tasks.launch { store.cancelPairing(workspaceId) }
        }
    }

    val requesterBusy = pairingState is E2eePairingState.CreatingCode || pairingState is E2eePairingState.Submitting
    val approverBusy = approverStep is E2eeApproverStep.SubmittingCode ||
        (approverStep as? E2eeApproverStep.Review)?.submitting == true
    val busy = requesterBusy || approverBusy

    LaunchedEffect(busy) {
        onBusyChange(busy)
    }
    DisposableEffect(Unit) {
        onDispose { onBusyChange(false) }
    }

    BackHandler(enabled = busy) { /* Wait for in-flight pairing request to settle. */ }

    val pageColor = colors.bgGrouped
    Scaffold(
        containerColor = pageColor,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            LodyGlassPageHeader(
                title = stringResource(R.string.e2ee_pairing_title),
                backLabel = stringResource(R.string.settings_agent_back),
                onBack = {
                    if (!busy) {
                        approverController.clearSensitiveState()
                        tasks.launch { store.cancelPairing(workspaceId) }
                        onBack()
                    }
                },
                backEnabled = !busy,
            )
        },
    ) { padding ->
        CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides pageColor) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = padding.calculateTopPadding())
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(
                        start = LodyLayout.screenPaddingX,
                        end = LodyLayout.screenPaddingX,
                        top = LodySpacing.md,
                        bottom = padding.calculateBottomPadding() + LodySpacing.xxl,
                    )
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.spacedBy(LodyLayout.sectionGap),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                PairingRoleSegmentedSwitch(
                    selected = role,
                    enabled = !busy,
                    onSelect = { next -> role = next },
                )

                when (role) {
                    E2eePairingRole.Requester -> RequesterPairingContent(
                        store = store,
                        workspaceId = workspaceId,
                        pairingState = pairingState,
                        workspaceState = currentWsState,
                        snackbar = snackbar,
                        onCompleted = onCompleted,
                    )

                    E2eePairingRole.Approver -> ApproverPairingContent(
                        controller = approverController,
                        workspaces = workspaces,
                        activeWorkspaceId = workspaceId,
                        onDone = { onCompleted(workspaceId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun PairingRoleSegmentedSwitch(
    selected: E2eePairingRole,
    enabled: Boolean,
    onSelect: (E2eePairingRole) -> Unit,
) {
    val colors = LodyTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .lodyFloatingCapsule()
            .padding(LodySpacing.xxs),
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xxs),
    ) {
        val options = listOf(
            E2eePairingRole.Requester to stringResource(R.string.e2ee_pairing_role_requester),
            E2eePairingRole.Approver to stringResource(R.string.e2ee_pairing_role_approver),
        )
        for ((item, label) in options) {
            val isSelected = selected == item
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = LodySize.controlMd)
                    .then(if (isSelected) Modifier.lodyFloatingSelection(CircleShape) else Modifier)
                    .clip(CircleShape)
                    .clickable(enabled = enabled, role = Role.Tab) { onSelect(item) }
                    .semantics { this.selected = isSelected }
                    .testTag("e2ee-pairing-role-${item.name.lowercase()}"),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    style = LodyTheme.typography.subhead,
                    color = if (isSelected) colors.textPrimary else colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = LodySpacing.md),
                )
            }
        }
    }
}

@Composable
private fun RequesterPairingContent(
    store: E2eeSessionStore,
    workspaceId: String,
    pairingState: E2eePairingState,
    workspaceState: E2eeWorkspaceState?,
    snackbar: SnackbarHostState,
    onCompleted: (String) -> Unit,
) {
    val colors = LodyTheme.colors
    val context = LocalContext.current
    val tasks = rememberCoroutineScope()
    val copiedMsg = stringResource(R.string.e2ee_pairing_code_copied)

    LaunchedEffect(workspaceId) {
        val current = store.pairingState.value
        if (current is E2eePairingState.Idle || current is E2eePairingState.Failed) {
            store.startPairing(workspaceId)
        }
    }

    LaunchedEffect(workspaceId, pairingState) {
        if (pairingState is E2eePairingState.ShowingCode) {
            do {
                delay(1_500L)
            } while (store.pollPairing(workspaceId, pairingState))
        }
    }

    LaunchedEffect(pairingState, workspaceState?.kind) {
        if (pairingState is E2eePairingState.Completed) {
            onCompleted(pairingState.workspaceId)
        } else if (workspaceState?.kind == E2eeWorkspaceStateKind.READY) {
            onCompleted(workspaceId)
        }
    }

    when (pairingState) {
        E2eePairingState.Idle, E2eePairingState.CreatingCode -> {
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = LodySpacing.xxl),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
            ) {
                LodyLoadingIndicator(Modifier.size(LodySize.controlMd), color = colors.accentDefault)
                Text(
                    text = stringResource(R.string.e2ee_pairing_generating_code),
                    style = LodyTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    textAlign = TextAlign.Center,
                )
            }
        }

        is E2eePairingState.ShowingCode -> {
            val formattedCode = remember(pairingState.code) { CrockfordBase32.formatGrouped(pairingState.code) }
            val pairingUri = remember(pairingState.code) { E2eePairingLinks.buildPairingUri(pairingState.code) }
            val startMs = remember(pairingState.expiresAtMs) { System.currentTimeMillis() }
            var elapsedMs by remember(pairingState.expiresAtMs) { mutableLongStateOf(0L) }

            LaunchedEffect(pairingState.expiresAtMs) {
                val expiresAt = pairingState.expiresAtMs ?: return@LaunchedEffect
                while (startMs + elapsedMs < expiresAt) {
                    delay(1_000L)
                    elapsedMs += 1_000L
                }
            }

            val remainingSec = pairingState.expiresAtMs?.let { ((it - (startMs + elapsedMs)) / 1_000L).coerceAtLeast(0L) }
            val expired = remainingSec == 0L

            E2eePairingQrCard(
                payload = pairingUri,
                contentDescription = stringResource(R.string.e2ee_pairing_qr_accessibility),
            )

            LodyFormSection(
                header = stringResource(R.string.e2ee_pairing_code_label),
                footer = if (remainingSec != null) {
                    if (expired) {
                        stringResource(R.string.e2ee_pairing_code_expired)
                    } else {
                        stringResource(R.string.e2ee_pairing_code_expires_in, formatDurationSeconds(remainingSec))
                    }
                } else {
                    stringResource(R.string.e2ee_pairing_code_hint)
                },
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    Text(
                        text = formattedCode,
                        style = LodyTheme.typography.code,
                        color = colors.textPrimary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.testTag("e2ee-pairing-requester-code"),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
            ) {
                LodyGlassCapsuleButton(
                    text = stringResource(R.string.e2ee_pairing_copy_code),
                    onClick = {
                        copySensitiveText(context, formattedCode, label = "pairing-code")
                        tasks.launch { snackbar.showSnackbar(copiedMsg) }
                    },
                    modifier = Modifier.weight(1f).testTag("e2ee-pairing-copy-button"),
                )
                LodyGlassCapsuleButton(
                    text = stringResource(R.string.e2ee_pairing_refresh_code),
                    onClick = { tasks.launch { store.startPairing(workspaceId) } },
                    modifier = Modifier.weight(1f),
                )
            }

            RequesterDiscoveryStatusCard(workspaceState = workspaceState)
        }

        is E2eePairingState.AwaitingApproval -> {
            val formattedSafety = E2eeRedaction.formatSafetyNumber(
                pairingState.safetyNumber ?: workspaceState?.safetyNumber,
            )
            RequesterDiscoveryStatusCard(
                workspaceState = workspaceState,
                overrideSafetyNumber = formattedSafety,
                awaitingApprovalOverride = true,
            )
        }

        is E2eePairingState.Completed -> {
            LodyFormSection {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(LodySpacing.lg),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                ) {
                    Icon(LodyIcons.StateDone, contentDescription = null, tint = colors.successDefault, modifier = Modifier.size(LodyIconSize.md))
                    Text(
                        text = stringResource(R.string.e2ee_pairing_completed_message),
                        style = LodyTheme.typography.body,
                        color = colors.textPrimary,
                    )
                }
            }
        }

        is E2eePairingState.Failed -> {
            LodyFormNotice(
                lines = listOf(
                    // A known code reads localized; the runtime's English diagnostic must not win over it.
                    when (pairingState.code) {
                        "e2ee_pairing_preview_unavailable" -> stringResource(R.string.e2ee_pairing_preview_unavailable)
                        "invalid_pairing_code" -> stringResource(R.string.e2ee_pairing_invalid_code)
                        else -> E2eeRedaction.sanitize(pairingState.message)
                            ?: stringResource(R.string.e2ee_pairing_failed_message)
                    },
                ),
                tone = LodyNoticeTone.Danger,
            )
            LodyGlassCapsuleButton(
                text = stringResource(R.string.e2ee_gate_action_retry),
                onClick = { tasks.launch { store.startPairing(workspaceId) } },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        E2eePairingState.Scanning, E2eePairingState.Submitting -> Unit
    }
}

@Composable
private fun RequesterDiscoveryStatusCard(
    workspaceState: E2eeWorkspaceState?,
    overrideSafetyNumber: String? = null,
    awaitingApprovalOverride: Boolean = false,
) {
    val colors = LodyTheme.colors
    val kind = workspaceState?.kind
    val safetyNumber = overrideSafetyNumber ?: E2eeRedaction.formatSafetyNumber(workspaceState?.safetyNumber)

    val statusText = when {
        awaitingApprovalOverride || kind == E2eeWorkspaceStateKind.AWAITING_APPROVAL ->
            stringResource(R.string.e2ee_pairing_discovery_awaiting_approval)
        kind == E2eeWorkspaceStateKind.AWAITING_KEYS ->
            stringResource(R.string.e2ee_pairing_discovery_awaiting_keys)
        kind == E2eeWorkspaceStateKind.READY ->
            stringResource(R.string.e2ee_pairing_completed_message)
        else -> stringResource(R.string.e2ee_pairing_discovery_waiting)
    }

    LodyFormSection(
        header = stringResource(R.string.e2ee_pairing_discovery_header),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md)
                .testTag("e2ee-pairing-discovery-status"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
        ) {
            LodyLoadingIndicator(Modifier.size(LodyIconSize.md), color = colors.accentDefault)
            Text(
                text = statusText,
                style = LodyTheme.typography.bodySmall,
                color = colors.textPrimary,
                modifier = Modifier.weight(1f),
            )
        }
        if (safetyNumber != null) {
            LodyFormDivider()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
            ) {
                Text(
                    text = stringResource(R.string.e2ee_gate_safety_number_label),
                    style = LodyTheme.typography.footnote,
                    color = colors.textSecondary,
                )
                Text(
                    text = safetyNumber,
                    style = LodyTheme.typography.code,
                    color = colors.textPrimary,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun ApproverPairingContent(
    controller: E2eePairingApproverController,
    workspaces: List<Workspace>,
    activeWorkspaceId: String?,
    onDone: () -> Unit,
) {
    val colors = LodyTheme.colors
    val tasks = rememberCoroutineScope()
    val step by controller.step.collectAsState()
    val codeInput by controller.codeInput.collectAsState()
    var entryMode by remember { mutableStateOf(ApproverEntryMode.ScanQr) }

    LaunchedEffect(step) {
        if (step is E2eeApproverStep.Input && (step as E2eeApproverStep.Input).prefilledFromDeepLink) {
            entryMode = ApproverEntryMode.ManualCode
        }
    }

    when (val current = step) {
        is E2eeApproverStep.Input -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
            ) {
                val scanLabel = stringResource(R.string.e2ee_pairing_tab_scan_qr)
                val manualLabel = stringResource(R.string.e2ee_pairing_tab_manual)
                LodyGlassCapsuleButton(
                    text = scanLabel,
                    onClick = { entryMode = ApproverEntryMode.ScanQr },
                    role = LodyGlassButtonRole.Primary,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("e2ee-pairing-entry-scan"),
                )
                LodyGlassCapsuleButton(
                    text = manualLabel,
                    onClick = { entryMode = ApproverEntryMode.ManualCode },
                    role = LodyGlassButtonRole.Primary,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("e2ee-pairing-entry-manual"),
                )
            }

            if (entryMode == ApproverEntryMode.ScanQr) {
                E2eeQrScannerView(
                    purpose = QrScanPurpose.Pairing,
                    enabled = true,
                    onCodeScanned = { scannedCode ->
                        controller.updateCodeInput(CrockfordBase32.formatGrouped(scannedCode))
                        tasks.launch {
                            controller.submitPairingCode(scannedCode, workspaces, activeWorkspaceId)
                        }
                    },
                    onFallbackToManual = { entryMode = ApproverEntryMode.ManualCode },
                )
            } else {
                val normalized = CrockfordBase32.normalize(codeInput)
                val valid = CrockfordBase32.isValidPairingCode(codeInput)

                LodyFormSection(
                    header = stringResource(R.string.e2ee_pairing_manual_header),
                    footer = stringResource(
                        R.string.e2ee_pairing_manual_counter,
                        normalized.length,
                        CrockfordBase32.PAIRING_CODE_LENGTH,
                    ),
                ) {
                    LodyFormTextField(
                        value = codeInput,
                        onValueChange = { controller.updateCodeInput(it.take(40)) },
                        placeholder = stringResource(R.string.e2ee_pairing_manual_placeholder),
                        autoFocus = current.prefilledFromDeepLink,
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.Characters,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (valid) {
                                    tasks.launch {
                                        controller.submitPairingCode(codeInput, workspaces, activeWorkspaceId)
                                    }
                                }
                            },
                        ),
                        modifier = Modifier.testTag("e2ee-pairing-manual-input"),
                    )
                }

                LodyGlassCapsuleButton(
                    text = stringResource(R.string.e2ee_pairing_submit_code),
                    onClick = {
                        tasks.launch {
                            controller.submitPairingCode(codeInput, workspaces, activeWorkspaceId)
                        }
                    },
                    enabled = valid,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("e2ee-pairing-submit-button"),
                )
            }
        }

        E2eeApproverStep.SubmittingCode -> {
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = LodySpacing.xxl),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
            ) {
                LodyLoadingIndicator(Modifier.size(LodySize.controlMd), color = colors.accentDefault)
                Text(
                    text = stringResource(R.string.e2ee_pairing_verifying_code),
                    style = LodyTheme.typography.bodySmall,
                    color = colors.textSecondary,
                )
            }
        }

        is E2eeApproverStep.Review -> {
            val hasSafetyNumber = !current.safetyNumber.isNullOrBlank()
            if (hasSafetyNumber) {
                LodyFormSection(
                    header = stringResource(R.string.e2ee_gate_safety_number_label),
                    footer = stringResource(R.string.e2ee_pairing_safety_compare_hint),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = current.safetyNumber!!,
                            style = LodyTheme.typography.code,
                            color = colors.textPrimary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.testTag("e2ee-pairing-approver-safety"),
                        )
                    }
                }
            } else {
                LodyFormNotice(
                    lines = listOf(stringResource(R.string.e2ee_pairing_safety_unavailable)),
                    tone = LodyNoticeTone.Warning,
                    modifier = Modifier.testTag("e2ee-pairing-approver-safety-missing"),
                )
            }

            LodyFormSection(
                header = stringResource(R.string.e2ee_pairing_workspaces_header),
                footer = stringResource(R.string.e2ee_pairing_workspaces_footer),
            ) {
                if (current.candidates.isEmpty()) {
                    Text(
                        text = stringResource(R.string.e2ee_pairing_no_pending_requests),
                        style = LodyTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        modifier = Modifier.padding(LodySpacing.lg),
                    )
                } else {
                    current.candidates.forEachIndexed { index, candidate ->
                        if (index > 0) LodyFormDivider()
                        val hasRequest = !candidate.effectiveRequestId.isNullOrBlank()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = LodySize.controlLg)
                                .clickable(enabled = !current.submitting && hasRequest) {
                                    controller.toggleWorkspaceSelection(candidate.workspaceId)
                                }
                                .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm)
                                .testTag("e2ee-pairing-workspace-${candidate.workspaceId}"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                        ) {
                            Checkbox(
                                checked = candidate.selected,
                                onCheckedChange = {
                                    if (!current.submitting && hasRequest) {
                                        controller.toggleWorkspaceSelection(candidate.workspaceId)
                                    }
                                },
                                enabled = !current.submitting && hasRequest,
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = candidate.workspaceName,
                                    style = LodyTheme.typography.body,
                                    color = if (hasRequest) colors.textPrimary else colors.textDisabled,
                                )
                                val subtitle = buildString {
                                    append(
                                        candidate.pendingRequest?.let { req ->
                                            listOfNotNull(req.deviceName, req.platform).joinToString(" · ")
                                        } ?: stringResource(R.string.e2ee_pairing_workspace_no_request),
                                    )
                                    val candidateSafety = candidate.safetyNumber
                                    if (!candidateSafety.isNullOrBlank() && candidateSafety != current.safetyNumber) {
                                        append("\n")
                                        append(candidateSafety)
                                    }
                                }
                                Text(
                                    text = subtitle,
                                    style = LodyTheme.typography.footnote,
                                    color = colors.textSecondary,
                                )
                            }
                        }
                    }
                }
            }

            LodyFormSection {
                val canVerifySafety = current.canVerifySafetyNumber
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = LodySize.controlLg)
                        .clickable(enabled = !current.submitting && canVerifySafety) {
                            controller.setSafetyNumberVerified(!current.safetyNumberVerified)
                        }
                        .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm)
                        .testTag("e2ee-pairing-confirm-safety-checkbox"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                ) {
                    Checkbox(
                        checked = current.safetyNumberVerified,
                        onCheckedChange = { controller.setSafetyNumberVerified(it) },
                        enabled = !current.submitting && canVerifySafety,
                    )
                    Text(
                        text = stringResource(R.string.e2ee_pairing_confirm_safety_match),
                        style = LodyTheme.typography.bodySmall,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
            ) {
                LodyGlassCapsuleButton(
                    text = stringResource(R.string.e2ee_pairing_approve_selected),
                    onClick = { tasks.launch { controller.decideSelected(approve = true) } },
                    enabled = current.canApprove,
                    loading = current.submitting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("e2ee-pairing-approve-button"),
                )
                LodyGlassCapsuleButton(
                    text = stringResource(R.string.e2ee_pairing_reject_selected),
                    onClick = { tasks.launch { controller.decideSelected(approve = false) } },
                    enabled = current.canReject,
                    role = LodyGlassButtonRole.Destructive,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("e2ee-pairing-reject-button"),
                )
            }
        }

        is E2eeApproverStep.Completed -> {
            LodyFormSection {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(LodySpacing.lg)
                        .testTag("e2ee-pairing-approver-completed"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                ) {
                    Icon(
                        imageVector = if (current.rejected) LodyIcons.Close else LodyIcons.StateDone,
                        contentDescription = null,
                        tint = if (current.rejected) colors.textSecondary else colors.successDefault,
                        modifier = Modifier.size(LodyIconSize.md),
                    )
                    Text(
                        text = stringResource(
                            if (current.rejected) {
                                R.string.e2ee_pairing_rejected_summary
                            } else {
                                R.string.e2ee_pairing_approved_summary
                            },
                            current.workspaceIds.size,
                        ),
                        style = LodyTheme.typography.body,
                        color = colors.textPrimary,
                    )
                }
            }
            LodyGlassCapsuleButton(
                text = stringResource(R.string.preview_ok),
                onClick = onDone,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        is E2eeApproverStep.Failed -> {
            val message = when (current.code) {
                "invalid_pairing_code" -> stringResource(R.string.e2ee_pairing_invalid_code)
                "e2ee_pairing_preview_unavailable" -> stringResource(R.string.e2ee_pairing_preview_unavailable)
                else -> current.sanitizedMessage ?: stringResource(R.string.e2ee_pairing_failed_message)
            }
            LodyFormNotice(
                lines = listOf(message),
                tone = LodyNoticeTone.Danger,
                modifier = Modifier.testTag("e2ee-pairing-approver-error"),
            )
            LodyGlassCapsuleButton(
                text = stringResource(R.string.e2ee_gate_action_retry),
                onClick = { controller.resetToInput() },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

private fun formatDurationSeconds(totalSeconds: Long): String {
    val min = totalSeconds / 60L
    val sec = totalSeconds % 60L
    return "%d:%02d".format(min, sec)
}
