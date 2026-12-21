package app.lody.android.home

import app.lody.android.designsystem.LodyDropdownMenu as DropdownMenu
import app.lody.android.designsystem.LodyDropdownMenuItem as DropdownMenuItem
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.lody.android.R
import app.lody.android.LodyApplication
import app.lody.android.cloud.CloudMachineDisplayInfo
import app.lody.android.cloud.CloudMachineDisplayState
import app.lody.android.cloud.CloudMachineFormatting
import app.lody.android.create.ComposerRunConfigSheet
import app.lody.android.create.PickerOption
import app.lody.android.designsystem.*
import app.lody.android.runtime.RoleSetting
import app.lody.android.runtime.RoleTargetState

@Composable
internal fun RoleEditorPage(
    draft: RoleEditorDraft,
    access: RoleEditAccess,
    busy: Boolean,
    mutating: Boolean,
    error: String?,
    workspaceId: String? = null,
    onBack: () -> Unit,
    onSave: () -> Unit,
    onDelete: (RoleSetting) -> Unit,
    onOpenPrompt: () -> Unit,
) {
    val base = draft.base
    val editable = access.isEditable
    val readOnly = access.isReadOnly
    val validationErrors = draft.validationErrors()
    val collidingAliases = draft.collidingAliasMachineIds()
    val valid = validationErrors.isEmpty()

    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val cloudRepo = remember(appContext) { runCatching { (appContext as? LodyApplication)?.cloudMachines }.getOrNull() }
    val cloudInfoMap by remember(cloudRepo, workspaceId) {
        if (cloudRepo != null && !workspaceId.isNullOrEmpty()) cloudRepo.observeDisplayInfo(workspaceId) else kotlinx.coroutines.flow.emptyFlow()
    }.collectAsState(initial = emptyMap())

    var showEmojiSheet by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var addMachineMenuOpen by remember { mutableStateOf(false) }
    var runConfigMachineId by remember { mutableStateOf<String?>(null) }

    ProviderSubpageScaffold(
        title = stringResource(if (base == null) R.string.roles_add else R.string.roles_edit),
        onBack = onBack,
        actions = {
            if (!readOnly) {
                if (mutating) {
                    Box(Modifier.size(LodySize.controlMd), contentAlignment = Alignment.Center) {
                        LodyLoadingIndicator(Modifier.size(LodyIconSize.md), color = LodyTheme.colors.accentFg)
                    }
                } else {
                    LodyRoundGlassButton(
                        icon = LodyIcons.Check,
                        contentDescription = stringResource(R.string.settings_agent_save),
                        onClick = onSave,
                        enabled = editable && valid,
                        visualSize = LodySize.controlMd,
                        fillAlpha = LodyOpacity.glassControlFill,
                    )
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(top = LodySpacing.sm, bottom = LodySpacing.xxl),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.lg),
        ) {
            if (busy && !mutating) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = LodyLayout.screenPaddingX).clip(RoundedCornerShape(LodyRadius.full)),
                    color = LodyTheme.colors.accentDefault,
                    trackColor = LodyTheme.colors.fillTertiary,
                )
            }

            val topNotice = when {
                error != null -> roleErrorText(error) to LodyNoticeTone.Danger
                access == RoleEditAccess.ReadOnly.NotOwner -> stringResource(R.string.roles_read_only) to LodyNoticeTone.Warning
                access == RoleEditAccess.ReadOnly.Cached -> stringResource(R.string.roles_cached_read_only) to LodyNoticeTone.Warning
                access == RoleEditAccess.ReadOnly.ExceedsLimits -> stringResource(R.string.roles_invalid) to LodyNoticeTone.Warning
                else -> null
            }
            if (topNotice != null) {
                LodyFormNotice(
                    lines = listOf(topNotice.first),
                    tone = topNotice.second,
                    modifier = Modifier.padding(horizontal = LodyLayout.screenPaddingX),
                )
            }

            // 1. Compact Identity Hero Card (Emoji + Name + @mention pill + sleek borderless Description)
            RoleIdentityHeroCard(
                draft = draft,
                editable = editable,
                readOnly = readOnly,
                nameTaken = RoleValidationError.NameTaken in validationErrors,
                onTapEmoji = { if (editable) showEmojiSheet = true },
            )

            // 2. "Runs on" section header + Add machine menu
            val addable = draft.addableMachines
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = LodyLayout.screenPaddingX + LodySpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.roles_runs_on),
                    style = LodyTheme.typography.footnote.copy(fontWeight = FontWeight.SemiBold),
                    color = LodyTheme.colors.textSecondary,
                    modifier = Modifier.weight(1f),
                )
                if (editable && addable.isNotEmpty()) {
                    Box {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(LodyRadius.full))
                                .background(LodyTheme.colors.accentSubtle)
                                .clickable(role = Role.Button) { addMachineMenuOpen = true }
                                .padding(horizontal = LodySpacing.md, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(LodyIcons.Plus, null, Modifier.size(13.dp), tint = LodyTheme.colors.accentFg)
                            Text(
                                stringResource(R.string.roles_add_machine),
                                style = LodyTheme.typography.caption.copy(fontWeight = FontWeight.SemiBold),
                                color = LodyTheme.colors.accentFg,
                            )
                        }
                        DropdownMenu(
                            expanded = addMachineMenuOpen,
                            onDismissRequest = { addMachineMenuOpen = false },
                        ) {
                            addable.forEach { machine ->
                                val addCloud = cloudInfoMap[machine.id]
                                DropdownMenuItem(
                                    text = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                                        ) {
                                            if (addCloud != null) {
                                                Icon(LodyIcons.Cloud, null, Modifier.size(14.dp), tint = LodyTheme.colors.iconSecondary)
                                            } else if (machine.online != null) {
                                                OnlineStatusDot(online = machine.online)
                                            } else {
                                                Icon(LodyIcons.Desktop, null, Modifier.size(14.dp), tint = LodyTheme.colors.iconSecondary)
                                            }
                                            val label = if (addCloud != null && addCloud.displayState != CloudMachineDisplayState.AWAKE) {
                                                "${machine.name} · ${stringResource(CloudMachineFormatting.displayStateShortLabelRes(addCloud.displayState))}"
                                            } else machine.name
                                            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    },
                                    onClick = {
                                        addMachineMenuOpen = false
                                        draft.addMachine(machine.id)
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // 3. Compact Machine Target Cards (Computer + Composer-style Model·Effort summary row)
            val multiTarget = draft.targets.size > 1
            draft.targets.forEach { target ->
                RoleCompactTargetCard(
                    draft = draft,
                    target = target,
                    multiTarget = multiTarget,
                    editable = editable,
                    aliasTaken = target.machineId in collidingAliases,
                    cloudInfoMap = cloudInfoMap,
                    onOpenRunConfig = { runConfigMachineId = target.machineId },
                )
            }

            // 4. Behavior Card (Instructions Level-3 + Workspace Shared Switch — zero footers)
            ProviderCardGroup {
                val promptTrimmed = draft.promptPrefix.trim()
                val promptPreview = remember(promptTrimmed) {
                    promptTrimmed.lineSequence().firstOrNull()?.take(48).orEmpty()
                }
                ProviderNavRow(
                    title = stringResource(R.string.roles_prompt),
                    icon = LodyIcons.Quote,
                    value = promptPreview.ifEmpty { null },
                    enabled = true,
                    onClick = onOpenPrompt,
                )
                ProviderCardDivider()
                ProviderSwitchRow(
                    label = stringResource(R.string.roles_workspace),
                    icon = LodyIcons.Users,
                    checked = draft.shared,
                    enabled = editable,
                    onChange = { draft.shared = it },
                )
            }

            // 5. Destructive Delete Card
            if (base != null && !readOnly) {
                ProviderCardGroup {
                    ProviderNavRow(
                        title = stringResource(R.string.roles_delete),
                        icon = LodyIcons.Trash,
                        destructive = true,
                        showChevron = false,
                        enabled = editable,
                        onClick = { confirmDelete = true },
                    )
                }
            }
        }
    }

    // Composer-style Run Configuration Sheet
    val sheetMachineId = runConfigMachineId
    val sheetTarget = sheetMachineId?.let { id -> draft.targets.firstOrNull { it.machineId == id } }
    if (sheetTarget != null && editable) {
        RoleRunConfigSheet(
            draft = draft,
            target = sheetTarget,
            multiTarget = draft.targets.size > 1,
            onDismiss = { runConfigMachineId = null },
        )
    }

    if (showEmojiSheet) {
        RoleEmojiSheet(
            selected = draft.emoji,
            onSelect = { glyph ->
                draft.emoji = glyph
                showEmojiSheet = false
            },
            onDismiss = { showEmojiSheet = false },
        )
    }

    if (confirmDelete && base != null) {
        RoleGlassDeleteDialog(
            roleName = base.name,
            onConfirm = {
                confirmDelete = false
                onDelete(base)
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun RoleIdentityHeroCard(
    draft: RoleEditorDraft,
    editable: Boolean,
    readOnly: Boolean,
    nameTaken: Boolean,
    onTapEmoji: () -> Unit,
) {
    val colors = LodyTheme.colors
    val slug = RoleEditorDraft.normalizeMentionSlug(draft.name)
    ProviderCardGroup {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
        ) {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clickable(enabled = editable, role = Role.Button, onClick = onTapEmoji),
            ) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .clip(RoundedCornerShape(16.dp))
                        .background(colors.fillTertiary),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(draft.emoji, fontSize = 28.sp)
                }
                if (editable) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .offset(x = 2.dp, y = 2.dp)
                            .size(20.dp)
                            .clip(CircleShape)
                            .background(colors.bgRaised)
                            .border(1.dp, colors.borderSubtle, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(LodyIcons.Edit, null, Modifier.size(11.dp), tint = colors.iconSecondary)
                    }
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
            ) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                    if (draft.name.isEmpty()) {
                        Text(
                            stringResource(R.string.roles_name),
                            style = LodyTheme.typography.headline,
                            color = colors.textPlaceholder,
                            maxLines = 1,
                        )
                    }
                    BasicTextField(
                        value = draft.name,
                        onValueChange = { if (it.length <= RoleEditorDraft.MAX_NAME_LENGTH) draft.name = it },
                        enabled = editable,
                        singleLine = true,
                        textStyle = LodyTheme.typography.headline.copy(
                            color = if (editable) colors.textPrimary else colors.textSecondary,
                        ),
                        cursorBrush = SolidColor(colors.accentFg),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                ) {
                    if (slug.isNotEmpty() && draft.targets.size <= 1) {
                        ProviderPill(
                            text = "@$slug",
                            tone = if (nameTaken) ProviderBadgeTone.Destructive else ProviderBadgeTone.Neutral,
                        )
                    }
                    if (nameTaken) {
                        ProviderPill(
                            text = stringResource(R.string.roles_duplicate_short),
                            icon = LodyIcons.Alert,
                            tone = ProviderBadgeTone.Destructive,
                        )
                    } else if (readOnly) {
                        ProviderPill(
                            text = "",
                            icon = LodyIcons.Lock,
                            tone = ProviderBadgeTone.Neutral,
                        )
                    }
                }
            }
        }
        ProviderCardDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
        ) {
            Icon(LodyIcons.Quote, null, Modifier.size(LodyIconSize.sm), tint = colors.iconSecondary)
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (draft.description.isEmpty()) {
                    Text(
                        stringResource(R.string.roles_description),
                        style = LodyTheme.typography.subhead,
                        color = colors.textPlaceholder,
                        maxLines = 1,
                    )
                }
                BasicTextField(
                    value = draft.description,
                    onValueChange = { if (it.length <= RoleEditorDraft.MAX_DESCRIPTION_LENGTH) draft.description = it },
                    enabled = editable,
                    maxLines = 2,
                    textStyle = LodyTheme.typography.subhead.copy(
                        color = if (editable) colors.textPrimary else colors.textSecondary,
                    ),
                    cursorBrush = SolidColor(colors.accentFg),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun RoleCompactTargetCard(
    draft: RoleEditorDraft,
    target: RoleTargetDraft,
    multiTarget: Boolean,
    editable: Boolean,
    aliasTaken: Boolean,
    cloudInfoMap: Map<String, CloudMachineDisplayInfo>,
    onOpenRunConfig: () -> Unit,
) {
    val colors = LodyTheme.colors
    val cloudInfo = cloudInfoMap[target.machineId]
    val cap = remember(target, draft.capabilities) { draft.capabilityFor(target) }
    val issues = remember(target, draft.capabilities) { draft.issuesFor(target) }
    val online = draft.isOnline(target.machineId)
    val machineAgents = remember(draft.agents, target.machineId) { draft.agentsOn(target.machineId) }
    val selectedModelId = RoleEditorDraft.pinnedModelId(target, cap)
    val capabilitiesUnavailable = cap == null || !cap.hasAnyRunConfig(selectedModelId, target.configOptionValues)
    val canOpenRunConfig = editable && (machineAgents.isNotEmpty() || !capabilitiesUnavailable)
    val mentionSlug = draft.mentionSlugFor(target)

    ProviderCardGroup {
        // 1. Computer row (single-target picker OR multi-target header with @slug + remove icon)
        if (multiTarget) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
            ) {
                if (cloudInfo != null) {
                    Icon(LodyIcons.Cloud, null, Modifier.size(LodyIconSize.sm), tint = colors.iconSecondary)
                } else if (online != null) {
                    OnlineStatusDot(online = online)
                } else {
                    Icon(LodyIcons.Desktop, null, Modifier.size(LodyIconSize.sm), tint = colors.iconSecondary)
                }
                Text(
                    if (cloudInfo != null && cloudInfo.displayState != CloudMachineDisplayState.AWAKE) {
                        "${target.machineName} · ${stringResource(CloudMachineFormatting.displayStateShortLabelRes(cloudInfo.displayState))}"
                    } else target.machineName,
                    style = LodyTheme.typography.subhead.copy(fontWeight = FontWeight.SemiBold),
                    color = if (target.state == RoleTargetState.MachineUnavailable) colors.warningDefault else colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (mentionSlug.isNotEmpty()) {
                    ProviderPill(text = "@$mentionSlug", tone = ProviderBadgeTone.Neutral)
                }
                if (editable) {
                    Icon(
                        LodyIcons.Trash,
                        stringResource(R.string.roles_remove_machine),
                        Modifier
                            .size(LodyIconSize.sm)
                            .clickable(role = Role.Button) { draft.removeMachine(target.machineId) },
                        tint = colors.dangerDefault,
                    )
                }
            }
        } else {
            val machines = draft.availableMachines
            if (editable && machines.size > 1) {
                var open by remember { mutableStateOf(false) }
                Box {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = LodySize.listRow)
                            .clickable(role = Role.Button) { open = true }
                            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                    ) {
                        Icon(if (cloudInfo != null) LodyIcons.Cloud else LodyIcons.Desktop, null, Modifier.size(LodyIconSize.md), tint = colors.iconSecondary)
                        Text(
                            stringResource(R.string.roles_machine),
                            Modifier.weight(1f),
                            style = LodyTheme.typography.body,
                            color = colors.textPrimary,
                        )
                        if (cloudInfo == null && online != null) OnlineStatusDot(online = online)
                        val machineLabel = if (cloudInfo != null && cloudInfo.displayState != CloudMachineDisplayState.AWAKE) {
                            "${target.machineName} · ${stringResource(CloudMachineFormatting.displayStateShortLabelRes(cloudInfo.displayState))}"
                        } else target.machineName
                        Text(
                            machineLabel,
                            style = LodyTheme.typography.subhead,
                            color = if (target.state == RoleTargetState.MachineUnavailable) colors.warningDefault else colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 150.dp),
                        )
                        Icon(LodyIcons.Forward, null, Modifier.size(LodyIconSize.sm), tint = colors.iconTertiary)
                    }
                    DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.align(Alignment.TopEnd)) {
                        machines.forEach { m ->
                            val rowCloud = cloudInfoMap[m.id]
                            val rowLabel = if (rowCloud != null && rowCloud.displayState != CloudMachineDisplayState.AWAKE) {
                                "${m.name} · ${stringResource(CloudMachineFormatting.displayStateShortLabelRes(rowCloud.displayState))}"
                            } else m.name
                            DropdownMenuItem(
                                text = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                                    ) {
                                        if (rowCloud != null) {
                                            Icon(LodyIcons.Cloud, null, Modifier.size(LodyIconSize.xs), tint = colors.iconSecondary)
                                        } else if (m.online != null) {
                                            OnlineStatusDot(online = m.online)
                                        }
                                        Text(rowLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                },
                                onClick = {
                                    open = false
                                    draft.switchMachine(target.machineId, m.id)
                                },
                                trailingIcon = {
                                    if (m.id == target.machineId) {
                                        Icon(LodyIcons.Check, null, Modifier.size(LodyIconSize.sm), tint = colors.accentFg)
                                    }
                                },
                            )
                        }
                    }
                }
            } else {
                val readonlyValue = if (cloudInfo != null && cloudInfo.displayState != CloudMachineDisplayState.AWAKE) {
                    "${target.machineName} · ${stringResource(CloudMachineFormatting.displayStateShortLabelRes(cloudInfo.displayState))}"
                } else target.machineName
                ProviderNavRow(
                    title = stringResource(R.string.roles_machine),
                    icon = if (cloudInfo != null) LodyIcons.Cloud else LodyIcons.Desktop,
                    value = readonlyValue,
                    badge = if (target.state == RoleTargetState.MachineUnavailable) roleStateText(target.state) else null,
                    badgeTone = ProviderBadgeTone.Warning,
                    showChevron = false,
                    enabled = true,
                )
            }
        }

        // 2. Composer-style Run Config Summary Row (Model · Reasoning / Agent · Mode ›)
        ProviderCardDivider()
        val modelName = selectedModelId?.let { id ->
            cap?.models?.firstOrNull { it.id == id }?.name ?: id.takeIf { it.isNotBlank() }
        }
        val effortId = cap?.selectedEffort(selectedModelId, null, target.configOptionValues)
        val runConfigLabels = app.lody.android.runtime.rememberRunConfigLabels()
        val effortName = effortId?.let { id -> RoleEditorDraft.formatEffortLabel(cap.effortLabel(id, runConfigLabels)) }
        val perm = cap?.permissionMode(target.modeId, target.configOptionValues)
        val permId = perm?.value
        val permName = permId?.let { id -> runConfigLabels.mode(cap, id, perm.options.firstOrNull { it.id == id }?.name ?: id) }
        val isFullAccess = permId?.lowercase() in RoleEditorDraft.FULL_ACCESS_MODES
        val fastOn = cap?.fastOn(target.configOptionValues, selectedModelId) == true
        val planOn = cap?.planOn(target.configOptionValues) == true

        val subtitleParts = buildList {
            if (modelName != null) add(target.agentName)
            when {
                target.state != RoleTargetState.Configured -> add(roleStateText(target.state))
                capabilitiesUnavailable -> add(stringResource(R.string.roles_capabilities_unavailable))
                permName != null -> add(permName)
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 58.dp)
                .then(
                    if (canOpenRunConfig) Modifier.clickable(role = Role.Button, onClick = onOpenRunConfig)
                    else Modifier,
                )
                .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
        ) {
            AgentMark(
                cliType = target.cliType,
                agentType = target.agentType,
                tint = colors.textPrimary,
                modifier = Modifier.size(22.dp),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (modelName != null) {
                    Text(
                        text = buildAnnotatedString {
                            withStyle(SpanStyle(color = colors.textPrimary, fontWeight = FontWeight.SemiBold)) {
                                append(modelName)
                            }
                            if (!effortName.isNullOrBlank()) {
                                withStyle(SpanStyle(color = colors.textSecondary, fontWeight = FontWeight.Normal)) {
                                    append("  $effortName")
                                }
                            }
                        },
                        style = LodyTheme.typography.body,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Text(
                        text = target.agentName,
                        style = LodyTheme.typography.body.copy(fontWeight = FontWeight.SemiBold),
                        color = if (target.state == RoleTargetState.Configured) colors.textPrimary else colors.warningDefault,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (subtitleParts.isNotEmpty() || fastOn || planOn) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (isFullAccess && target.state == RoleTargetState.Configured && !capabilitiesUnavailable) {
                            Icon(LodyIcons.PermissionWarning, null, Modifier.size(12.dp), tint = colors.warningDefault)
                        }
                        if (subtitleParts.isNotEmpty()) {
                            Text(
                                subtitleParts.joinToString(" · "),
                                style = LodyTheme.typography.footnote,
                                color = if (target.state == RoleTargetState.Configured) colors.textSecondary else colors.warningDefault,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                        if (fastOn) {
                            Icon(LodyIcons.Activity, null, Modifier.size(12.dp), tint = colors.warningDefault)
                        }
                        if (planOn) {
                            Icon(LodyIcons.PermissionPlan, null, Modifier.size(12.dp), tint = colors.accentFg)
                        }
                    }
                }
            }
            if (issues.isNotEmpty()) {
                Icon(LodyIcons.Alert, null, Modifier.size(LodyIconSize.sm), tint = colors.warningDefault)
            }
            if (canOpenRunConfig) {
                Icon(LodyIcons.Forward, null, Modifier.size(LodyIconSize.sm), tint = colors.iconTertiary)
            }
        }

        // 3. Borderless inline @Alias row (multi-target only)
        if (multiTarget) {
            ProviderCardDivider()
            val fallbackSlug = RoleEditorDraft.mentionSlug(
                roleName = draft.name,
                alias = "",
                machineName = target.machineName,
                multiTarget = true,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
            ) {
                Icon(LodyIcons.AtSign, null, Modifier.size(LodyIconSize.sm), tint = colors.iconSecondary)
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (target.alias.isEmpty() && fallbackSlug.isNotEmpty()) {
                        Text(
                            fallbackSlug,
                            style = LodyTheme.typography.subhead,
                            color = colors.textPlaceholder,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = target.alias,
                        onValueChange = { if (it.length <= RoleEditorDraft.MAX_NAME_LENGTH) draft.setAlias(it, target.machineId) },
                        enabled = editable,
                        singleLine = true,
                        textStyle = LodyTheme.typography.subhead.copy(
                            color = if (editable) colors.textPrimary else colors.textSecondary,
                        ),
                        cursorBrush = SolidColor(colors.accentFg),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (aliasTaken) {
                    ProviderPill(
                        text = stringResource(R.string.roles_duplicate_short),
                        icon = LodyIcons.Alert,
                        tone = ProviderBadgeTone.Destructive,
                    )
                }
            }
        }

        // 4. Compatibility Issues Warning Banner (only if saved runConfig has unsupported values)
        if (issues.isNotEmpty()) {
            ProviderCardDivider()
            val lines = issues.map { issue ->
                when (issue) {
                    RoleRunConfigIssue.CapabilitiesUnknown -> stringResource(R.string.roles_issue_capabilities_unknown)
                    is RoleRunConfigIssue.ModelUnsupported -> stringResource(R.string.roles_issue_model_unsupported, issue.value)
                    is RoleRunConfigIssue.ModeUnsupported -> stringResource(R.string.roles_issue_mode_unsupported, issue.value)
                    is RoleRunConfigIssue.OptionUnsupported -> stringResource(R.string.roles_issue_option_unsupported, issue.configId)
                    is RoleRunConfigIssue.OptionValueUnsupported -> stringResource(R.string.roles_issue_option_value_unsupported, issue.configId, issue.value)
                }
            }
            LodyFormNotice(
                lines = lines,
                tone = LodyNoticeTone.Warning,
                modifier = Modifier.padding(LodySpacing.md),
            )
        }
    }
}

/**
 * Composer-style Run Configuration bottom sheet for an Agent Role target: reuses
 * [ComposerRunConfigSheet] directly inside [ModalBottomSheet] (never [LodyGlassFormSheet],
 * which adds an outer verticalScroll that conflicts with [RunConfigSheet]'s own verticalScroll).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RoleRunConfigSheet(
    draft: RoleEditorDraft,
    target: RoleTargetDraft,
    multiTarget: Boolean,
    onDismiss: () -> Unit,
) {
    val machineId = target.machineId
    val machineAgents = remember(draft.agents, machineId) { draft.agentsOn(machineId) }
    val cap = draft.capabilityFor(target)
    val selectedModelId = RoleEditorDraft.pinnedModelId(target, cap)
    val perm = cap?.permissionMode(target.modeId, target.configOptionValues)
    val runConfigLabels = app.lody.android.runtime.rememberRunConfigLabels()
    val modeLabel = when {
        perm?.configId != null && perm.configId == cap.permissionOption?.id -> runConfigLabels.title(cap, cap.permissionOption)
        perm?.configId != null && perm.configId == cap.modeOption?.id -> runConfigLabels.title(cap, cap.modeOption)
        else -> null
    }
    val sheetTitle = if (multiTarget) target.machineName else stringResource(R.string.create_run_config)
    val pageColor = LodyTheme.colors.bgBase
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = pageColor,
    ) {
        CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides pageColor) {
            ComposerRunConfigSheet(
                showRole = false,
                agentOptions = machineAgents.map { agent ->
                    PickerOption(
                        id = agent.id,
                        title = agent.name,
                        selected = agent.id == target.agentConfigId,
                        agent = (agent.cliType ?: "builtin") to (agent.agentType ?: ""),
                    )
                },
                agentLocked = machineAgents.size <= 1,
                capability = cap,
                modelId = selectedModelId,
                modelLabel = selectedModelId?.let { id -> cap?.models?.firstOrNull { it.id == id }?.name ?: id },
                effortId = cap?.selectedEffort(selectedModelId, null, target.configOptionValues),
                efforts = cap?.effortsFor(selectedModelId, target.configOptionValues).orEmpty(),
                modeId = perm?.value,
                modeOptions = perm?.options.orEmpty(),
                extraSelectValues = cap?.extraSelectOptions.orEmpty().associate { opt ->
                    opt.id to cap?.selectOptionValue(opt, target.configOptionValues)
                },
                planOn = cap?.planOn(target.configOptionValues),
                fastOn = cap?.fastOn(target.configOptionValues, selectedModelId),
                extraBooleans = cap?.extraBooleanSwitches.orEmpty().associate { opt ->
                    opt.id to cap?.switchOn(opt, target.configOptionValues)
                },
                title = sheetTitle,
                agentLabel = stringResource(R.string.roles_agent),
                modeLabel = modeLabel,
                onAction = { draft.apply(it, machineId) },
            )
        }
    }
}

@Composable
private fun RoleEmojiSheet(
    selected: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LodyTheme.colors
    var custom by remember { mutableStateOf("") }
    LodyGlassFormSheet(
        title = stringResource(R.string.roles_custom_emoji),
        closeLabel = stringResource(R.string.settings_agent_cancel),
        onDismiss = onDismiss,
    ) {
        LodyFormSection {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
            ) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (custom.isEmpty()) {
                        Text(
                            selected,
                            style = LodyTheme.typography.headline,
                            color = colors.textPlaceholder,
                        )
                    }
                    BasicTextField(
                        value = custom,
                        onValueChange = { next -> custom = next.trim().take(8) },
                        singleLine = true,
                        textStyle = LodyTheme.typography.headline.copy(color = colors.textPrimary),
                        cursorBrush = SolidColor(colors.accentFg),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (custom.isNotEmpty()) {
                    LodyRoundGlassButton(
                        icon = LodyIcons.Check,
                        contentDescription = stringResource(R.string.settings_agent_save),
                        onClick = { onSelect(custom) },
                        visualSize = LodySize.controlMd,
                        fillAlpha = LodyOpacity.glassControlFill,
                    )
                }
            }
        }
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(LodyRadius.lg))
                .background(colors.bgRaised)
                .padding(LodySpacing.sm),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
        ) {
            RoleEmojis.chunked(6).forEach { row ->
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                ) {
                    row.forEach { glyph ->
                        val isSelected = glyph == selected
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(LodyRadius.md))
                                .background(if (isSelected) colors.accentSubtle else Color.Transparent)
                                .clickable(role = Role.Button) { onSelect(glyph) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(glyph, fontSize = 26.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RoleGlassDeleteDialog(
    roleName: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LodyTheme.colors
    Dialog(onDismissRequest = onDismiss) {
        CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides colors.bgGrouped) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .lodyFloatingSurface(shape = RoundedCornerShape(LodyRadius.xl), elevation = LodyElevations.lg)
                    .padding(LodySpacing.xl),
                verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    Icon(LodyIcons.Trash, null, Modifier.size(LodyIconSize.md), tint = colors.dangerDefault)
                    Text(
                        stringResource(R.string.roles_delete),
                        style = LodyTheme.typography.headline,
                        color = colors.textPrimary,
                    )
                }
                Text(
                    stringResource(R.string.roles_delete_hint, roleName),
                    style = LodyTheme.typography.subhead,
                    color = colors.textSecondary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = LodySpacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm, Alignment.End),
                ) {
                    LodyGlassCapsuleButton(
                        text = stringResource(R.string.settings_agent_cancel),
                        onClick = onDismiss,
                    )
                    LodyGlassCapsuleButton(
                        text = stringResource(R.string.settings_agent_delete),
                        onClick = onConfirm,
                        role = LodyGlassButtonRole.Destructive,
                    )
                }
            }
        }
    }
}

private val RoleEmojis = listOf(
    "🪼", "🤖", "🧠", "🛠️", "🔍", "🧪", "📝", "🎨", "🚀", "🐛", "🔒", "📦",
    "🧭", "📊", "💡", "⚙️", "🧹", "🔧", "🧩", "📚", "🗂️", "🌐", "📱", "🖥️",
    "☁️", "🗄️", "🔥", "✅", "🎯", "🧑‍💻", "👀", "✍️", "🦉", "🐙", "🦊", "🐝",
)
