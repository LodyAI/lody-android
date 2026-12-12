package app.lody.android.home

import app.lody.android.designsystem.LodyDropdownMenu as DropdownMenu
import app.lody.android.designsystem.LodyDropdownMenuItem as DropdownMenuItem
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.lody.android.R
import app.lody.android.designsystem.*
import app.lody.android.runtime.CreationChoice
import app.lody.android.runtime.ProviderChoice
import app.lody.android.runtime.RoleSetting

@Composable
internal fun RoleEditorPage(
    draft: RoleEditorDraft,
    userId: String,
    live: Boolean,
    busy: Boolean,
    mutating: Boolean,
    uncertain: Boolean,
    error: String?,
    onBack: () -> Unit,
    onSave: () -> Unit,
    onDelete: (RoleSetting) -> Unit,
    onOpenModelPicker: (machineId: String) -> Unit,
    onOpenAgentPicker: (machineId: String) -> Unit,
    onOpenPrompt: () -> Unit,
) {
    val base = draft.base
    val ownerReadOnly = base != null && base.ownerUserId != userId
    val lengthReadOnly = base != null && (base.name.length > 60 || base.description.length > 140 || base.promptPrefix.length > 32000)
    val cachedReadOnly = base != null && !live
    val readOnly = ownerReadOnly || lengthReadOnly || cachedReadOnly
    val editable = !readOnly && !busy && !uncertain
    val validationErrors = draft.validationErrors()
    val valid = validationErrors.isEmpty()

    var showEmojiSheet by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var addMachineMenuOpen by remember { mutableStateOf(false) }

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

            // Read-only / save error notices
            val topNotice = when {
                error != null -> roleErrorText(error) to LodyNoticeTone.Danger
                ownerReadOnly -> stringResource(R.string.roles_read_only) to LodyNoticeTone.Warning
                cachedReadOnly -> stringResource(R.string.roles_cached_read_only) to LodyNoticeTone.Warning
                lengthReadOnly -> stringResource(R.string.roles_invalid) to LodyNoticeTone.Warning
                else -> null
            }
            if (topNotice != null) {
                LodyFormNotice(
                    lines = listOf(topNotice.first),
                    tone = topNotice.second,
                    modifier = Modifier.padding(horizontal = LodyLayout.screenPaddingX),
                )
            }

            // 1. Identity Hero Card (Emoji tile + inline Name + @mention pill + inline Description)
            RoleIdentityHeroCard(
                draft = draft,
                editable = editable,
                readOnly = readOnly,
                nameTaken = RoleValidationError.NameTaken in validationErrors,
                onTapEmoji = { if (editable) showEmojiSheet = true },
            )

            // 2. Runs on section header + Add machine button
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
                                DropdownMenuItem(
                                    text = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                                        ) {
                                            if (machine.online != null) {
                                                OnlineStatusDot(online = machine.online)
                                            } else {
                                                Icon(LodyIcons.Desktop, null, Modifier.size(14.dp), tint = LodyTheme.colors.iconSecondary)
                                            }
                                            Text(machine.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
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

            // 3. Machine Target Cards (collapsible accordion when 2+ targets)
            val multiTarget = draft.targets.size > 1
            draft.targets.forEach { target ->
                RoleTargetCard(
                    draft = draft,
                    target = target,
                    multiTarget = multiTarget,
                    expanded = !multiTarget || draft.expandedMachineId == target.machineId,
                    editable = editable,
                    aliasTaken = RoleValidationError.AliasTaken in validationErrors,
                    onToggleExpand = {
                        draft.expandedMachineId = if (draft.expandedMachineId == target.machineId) null else target.machineId
                    },
                    onOpenModelPicker = { onOpenModelPicker(target.machineId) },
                    onOpenAgentPicker = { onOpenAgentPicker(target.machineId) },
                )
            }

            // 4. Behavior Card (Instructions Level-3 + Workspace Shared Switch, zero verbose footers)
            ProviderCardGroup {
                val promptTrimmed = draft.promptPrefix.trim()
                val promptPreview = remember(promptTrimmed) {
                    promptTrimmed.lineSequence().firstOrNull()?.take(48).orEmpty()
                }
                ProviderNavRow(
                    title = stringResource(R.string.roles_prompt),
                    icon = LodyIcons.Quote,
                    value = promptPreview.ifEmpty { null },
                    badge = if (promptTrimmed.isNotEmpty()) "${promptTrimmed.length}" else null,
                    badgeTone = if (promptTrimmed.isNotEmpty()) ProviderBadgeTone.Accent else ProviderBadgeTone.Neutral,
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
                    .size(56.dp)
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
                        onValueChange = { if (it.length <= 60) draft.name = it },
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
                            tone = if (nameTaken) ProviderBadgeTone.Destructive else ProviderBadgeTone.Accent,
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
                .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
        ) {
            Icon(LodyIcons.FileText, null, Modifier.size(LodyIconSize.md), tint = colors.iconSecondary)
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
                    onValueChange = { if (it.length <= 140) draft.description = it },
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
private fun RoleTargetCard(
    draft: RoleEditorDraft,
    target: RoleTargetDraft,
    multiTarget: Boolean,
    expanded: Boolean,
    editable: Boolean,
    aliasTaken: Boolean,
    onToggleExpand: () -> Unit,
    onOpenModelPicker: () -> Unit,
    onOpenAgentPicker: () -> Unit,
) {
    val colors = LodyTheme.colors
    val selectors = remember(target, draft.capabilities) { draft.selectorsFor(target) }
    val issues = remember(target, draft.capabilities) { draft.issuesFor(target) }
    val online = draft.isOnline(target.machineId)
    val machineAgents = remember(draft.agents, target.machineId) { draft.agentsOn(target.machineId) }
    val mentionSlug = draft.mentionSlugFor(target)
    val runSummary = remember(target, draft.capabilities) { draft.runConfigSummaryFor(target) }

    ProviderCardGroup {
        // Multi-target collapsible header
        if (multiTarget) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button, onClick = onToggleExpand)
                    .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
            ) {
                if (online != null) {
                    OnlineStatusDot(online = online)
                } else {
                    Icon(LodyIcons.Desktop, null, Modifier.size(LodyIconSize.sm), tint = colors.iconSecondary)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                    ) {
                        Text(
                            target.machineName,
                            style = LodyTheme.typography.body.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (mentionSlug.isNotEmpty()) {
                            ProviderPill(text = "@$mentionSlug", tone = ProviderBadgeTone.Neutral)
                        }
                        if (target.state != "configured" || issues.isNotEmpty()) {
                            Icon(LodyIcons.Alert, null, Modifier.size(13.dp), tint = colors.warningDefault)
                        }
                    }
                    if (!expanded) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            AgentMark(target.cliType, target.agentType, colors.iconSecondary, Modifier.size(12.dp))
                            val collapsedLine = (listOf(target.agentName) + runSummary.take(2)).joinToString(" · ")
                            Text(
                                collapsedLine,
                                style = LodyTheme.typography.caption,
                                color = colors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Icon(
                    if (expanded) LodyIcons.Collapse else LodyIcons.Expand,
                    null,
                    Modifier.size(LodyIconSize.sm),
                    tint = colors.iconTertiary,
                )
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(Modifier.fillMaxWidth()) {
                var needsDivider = multiTarget
                @Composable
                fun dividerIfNeeded() {
                    if (needsDivider) ProviderCardDivider()
                    needsDivider = true
                }

                // 1. Machine row (single-target only)
                if (!multiTarget) {
                    val machines = draft.availableMachines
                    dividerIfNeeded()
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
                                Icon(LodyIcons.Desktop, null, Modifier.size(LodyIconSize.md), tint = colors.iconSecondary)
                                Text(
                                    stringResource(R.string.roles_machine),
                                    Modifier.weight(1f),
                                    style = LodyTheme.typography.body,
                                    color = colors.textPrimary,
                                )
                                if (online != null) OnlineStatusDot(online = online)
                                Text(
                                    target.machineName,
                                    style = LodyTheme.typography.subhead,
                                    color = if (target.state == "machineUnavailable") colors.warningDefault else colors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 150.dp),
                                )
                                Icon(LodyIcons.Forward, null, Modifier.size(LodyIconSize.sm), tint = colors.iconTertiary)
                            }
                            DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.align(Alignment.TopEnd)) {
                                machines.forEach { m ->
                                    DropdownMenuItem(
                                        text = {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                                            ) {
                                                if (m.online != null) OnlineStatusDot(online = m.online)
                                                Text(m.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                        ProviderNavRow(
                            title = stringResource(R.string.roles_machine),
                            icon = LodyIcons.Desktop,
                            value = target.machineName,
                            badge = if (target.state == "machineUnavailable") roleStateText(target.state) else null,
                            badgeTone = ProviderBadgeTone.Warning,
                            showChevron = false,
                            enabled = true,
                        )
                    }
                }

                // 2. Agent row (branded AgentMark + dropdown <=5 / Level-3 picker >5)
                dividerIfNeeded()
                val agentStatusText = if (target.state == "configured") target.agentName else "${target.agentName} · ${roleStateText(target.state)}"
                if (editable && machineAgents.isNotEmpty() && machineAgents.size <= 5) {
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
                            AgentMark(target.cliType, target.agentType, colors.textPrimary, Modifier.size(LodyIconSize.md))
                            Text(
                                stringResource(R.string.roles_agent),
                                Modifier.weight(1f),
                                style = LodyTheme.typography.body,
                                color = colors.textPrimary,
                            )
                            Text(
                                agentStatusText,
                                style = LodyTheme.typography.subhead,
                                color = if (target.state == "configured") colors.textSecondary else colors.warningDefault,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.widthIn(max = 170.dp),
                            )
                            Icon(LodyIcons.Forward, null, Modifier.size(LodyIconSize.sm), tint = colors.iconTertiary)
                        }
                        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.align(Alignment.TopEnd)) {
                            machineAgents.forEach { agent ->
                                DropdownMenuItem(
                                    text = {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                                        ) {
                                            AgentMark(agent.cliType, agent.agentType, colors.textPrimary, Modifier.size(16.dp))
                                            Text(agent.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    },
                                    onClick = {
                                        open = false
                                        draft.selectAgent(agent, target.machineId)
                                    },
                                    trailingIcon = {
                                        if (agent.id == target.agentConfigId) {
                                            Icon(LodyIcons.Check, null, Modifier.size(LodyIconSize.sm), tint = colors.accentFg)
                                        }
                                    },
                                )
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = LodySize.listRow)
                            .then(
                                if (editable && machineAgents.isNotEmpty()) {
                                    Modifier.clickable(role = Role.Button, onClick = onOpenAgentPicker)
                                } else {
                                    Modifier
                                },
                            )
                            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                    ) {
                        AgentMark(target.cliType, target.agentType, colors.textPrimary, Modifier.size(LodyIconSize.md))
                        Text(
                            stringResource(R.string.roles_agent),
                            Modifier.weight(1f),
                            style = LodyTheme.typography.body,
                            color = colors.textPrimary,
                        )
                        Text(
                            agentStatusText,
                            style = LodyTheme.typography.subhead,
                            color = if (target.state == "configured") colors.textSecondary else colors.warningDefault,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 170.dp),
                        )
                        if (editable && machineAgents.isNotEmpty()) {
                            Icon(LodyIcons.Forward, null, Modifier.size(LodyIconSize.sm), tint = colors.iconTertiary)
                        }
                    }
                }

                // 3. Run Configuration Controls (from live Capability)
                if (selectors.capabilitiesUnavailable) {
                    dividerIfNeeded()
                    ProviderNavRow(
                        title = stringResource(R.string.roles_model),
                        icon = LodyIcons.Cpu,
                        value = selectors.selectedModelId,
                        badge = stringResource(R.string.roles_capabilities_unavailable),
                        badgeTone = ProviderBadgeTone.Neutral,
                        showChevron = false,
                        enabled = false,
                    )
                } else {
                    // 3a. Model row -> Level-3 searchable ModelPickerPage
                    if (selectors.models.isNotEmpty() || !selectors.selectedModelId.isNullOrBlank()) {
                        dividerIfNeeded()
                        val selectedModelName = selectors.models.firstOrNull { it.id == selectors.selectedModelId }?.name
                            ?: selectors.selectedModelId
                        val unsupportedModel = !selectors.selectedModelId.isNullOrBlank() &&
                            selectors.models.none { it.id == selectors.selectedModelId }
                        ProviderNavRow(
                            title = stringResource(R.string.roles_model),
                            icon = LodyIcons.Cpu,
                            value = selectedModelName ?: "—",
                            placeholder = selectedModelName == null,
                            badge = if (unsupportedModel) "!" else null,
                            badgeTone = ProviderBadgeTone.Warning,
                            showChevron = editable && selectors.models.isNotEmpty(),
                            enabled = editable && selectors.models.isNotEmpty(),
                            onClick = if (editable && selectors.models.isNotEmpty()) onOpenModelPicker else null,
                        )
                    }

                    // 3b. Reasoning Effort (inline segmented 2-4 / dropdown 5+)
                    if (selectors.efforts.isNotEmpty()) {
                        dividerIfNeeded()
                        if (selectors.efforts.size in 2..4) {
                            ProviderSegmentedRow(
                                label = stringResource(R.string.roles_reasoning),
                                icon = LodyIcons.Sparkles,
                                options = selectors.efforts.map { it.id to it.name },
                                selectedId = selectors.selectedEffort.orEmpty(),
                                enabled = editable,
                                onSelect = { draft.selectEffort(it, target.machineId) },
                            )
                        } else {
                            ProviderChoiceRow(
                                label = stringResource(R.string.roles_reasoning),
                                icon = LodyIcons.Sparkles,
                                value = selectors.selectedEffort.orEmpty(),
                                choices = selectors.efforts.map { ProviderChoice(it.id, it.name) },
                                enabled = editable,
                                placeholder = "—",
                                onChange = { draft.selectEffort(it, target.machineId) },
                            )
                        }
                    }

                    // 3c. Mode / Permission (semantic shield icon + dropdown)
                    selectors.permission?.let { perm ->
                        dividerIfNeeded()
                        RolePermissionRow(
                            label = perm.label?.takeIf { it.isNotBlank() } ?: stringResource(R.string.roles_mode),
                            options = perm.options,
                            selectedId = perm.selectedId,
                            enabled = editable,
                            onSelect = { draft.selectPermission(it, target.machineId) },
                        )
                    }

                    // 3d. Fast / Speed Tier
                    selectors.fast?.let { fast ->
                        dividerIfNeeded()
                        val label = fast.label?.takeIf { it.isNotBlank() } ?: stringResource(R.string.roles_fast)
                        when {
                            fast.isToggle -> {
                                ProviderSwitchRow(
                                    label = label,
                                    icon = LodyIcons.Activity,
                                    checked = fast.enabled,
                                    enabled = editable,
                                    onChange = { draft.setFastToggle(it, target.machineId) },
                                )
                            }

                            fast.options.size in 2..4 -> {
                                ProviderSegmentedRow(
                                    label = label,
                                    icon = LodyIcons.Activity,
                                    options = fast.options.map { it.id to it.name },
                                    selectedId = fast.selectedTier.orEmpty(),
                                    enabled = editable,
                                    onSelect = { draft.selectFastTier(it, target.machineId) },
                                )
                            }

                            else -> {
                                ProviderChoiceRow(
                                    label = label,
                                    icon = LodyIcons.Activity,
                                    value = fast.selectedTier.orEmpty(),
                                    choices = fast.options.map { ProviderChoice(it.id, it.name) },
                                    enabled = editable,
                                    placeholder = "—",
                                    onChange = { draft.selectFastTier(it, target.machineId) },
                                )
                            }
                        }
                    }

                    // 3e. Plan Switch
                    selectors.plan?.let { plan ->
                        dividerIfNeeded()
                        ProviderSwitchRow(
                            label = stringResource(R.string.roles_plan),
                            icon = LodyIcons.PermissionPlan,
                            checked = plan.enabled,
                            enabled = editable,
                            onChange = { draft.setPlan(it, target.machineId) },
                        )
                    }

                    // 3f. Extra Dynamic ACP Options (fold behind collapsible row when 3+)
                    if (selectors.extraCount > 0) {
                        val shouldFold = selectors.extraCount >= 3
                        if (shouldFold) {
                            dividerIfNeeded()
                            ProviderNavRow(
                                title = stringResource(R.string.roles_more_options),
                                icon = LodyIcons.Settings,
                                badge = "${selectors.extraCount}",
                                badgeIcon = if (target.moreOptionsExpanded) LodyIcons.Collapse else LodyIcons.Expand,
                                badgeTone = ProviderBadgeTone.Neutral,
                                showChevron = false,
                                enabled = true,
                                onClick = { draft.toggleMoreOptions(target.machineId) },
                            )
                        }
                        AnimatedVisibility(
                            visible = !shouldFold || target.moreOptionsExpanded,
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut(),
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                selectors.extraSelects.forEach { extra ->
                                    ProviderCardDivider()
                                    val opt = extra.option
                                    val shortOptions = opt.options.size in 2..3 && opt.options.all { it.name.length <= 12 }
                                    if (shortOptions) {
                                        ProviderSegmentedRow(
                                            label = opt.name,
                                            icon = LodyIcons.Settings,
                                            options = opt.options.map { it.id to it.name },
                                            selectedId = extra.selectedId.orEmpty(),
                                            enabled = editable,
                                            onSelect = { draft.setConfigOption(opt.id, it, target.machineId) },
                                        )
                                    } else {
                                        ProviderChoiceRow(
                                            label = opt.name,
                                            icon = LodyIcons.Settings,
                                            value = extra.selectedId.orEmpty(),
                                            choices = opt.options.map { ProviderChoice(it.id, it.name) },
                                            enabled = editable,
                                            placeholder = "—",
                                            onChange = { draft.setConfigOption(opt.id, it, target.machineId) },
                                        )
                                    }
                                }
                                selectors.extraBooleans.forEach { extra ->
                                    ProviderCardDivider()
                                    ProviderSwitchRow(
                                        label = extra.option.name,
                                        icon = LodyIcons.Settings,
                                        checked = extra.enabled,
                                        enabled = editable,
                                        onChange = { draft.setConfigOption(extra.option.id, it, target.machineId) },
                                    )
                                }
                            }
                        }
                    }
                }

                // 4. Compatibility Issues Warning Banner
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

                // 5. Per-target Alias + Remove Machine (multi-target only)
                if (multiTarget) {
                    ProviderCardDivider()
                    val fallbackSlug = RoleEditorDraft.mentionSlug(
                        roleName = draft.name,
                        alias = "",
                        machineName = target.machineName,
                        multiTarget = true,
                    )
                    ProviderInlineInputRow(
                        label = stringResource(R.string.roles_alias),
                        icon = LodyIcons.AtSign,
                        value = target.alias,
                        onValueChange = { if (it.length <= 60) draft.setAlias(it, target.machineId) },
                        placeholder = fallbackSlug,
                        enabled = editable,
                        badge = if (aliasTaken) stringResource(R.string.roles_duplicate_short) else null,
                        badgeIcon = if (aliasTaken) LodyIcons.Alert else null,
                        badgeTone = ProviderBadgeTone.Destructive,
                    )
                    if (editable) {
                        ProviderCardDivider()
                        ProviderNavRow(
                            title = stringResource(R.string.roles_remove_machine),
                            icon = LodyIcons.Trash,
                            value = target.machineName,
                            destructive = true,
                            showChevron = false,
                            enabled = true,
                            onClick = { draft.removeMachine(target.machineId) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RolePermissionRow(
    label: String,
    options: List<CreationChoice>,
    selectedId: String?,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val selectedOption = options.firstOrNull { it.id == selectedId }
    val icon = permissionIconFor(selectedId)
    val tint = permissionTintFor(selectedId)
    val colors = LodyTheme.colors

    Box {
        ProviderNavRow(
            title = label,
            icon = icon,
            iconTint = tint,
            value = selectedOption?.name ?: selectedId ?: "—",
            placeholder = selectedOption == null && selectedId == null,
            enabled = enabled && options.isNotEmpty(),
            showChevron = enabled && options.isNotEmpty(),
            onClick = if (enabled && options.isNotEmpty()) { { open = true } } else null,
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.align(Alignment.TopEnd)) {
            options.forEach { opt ->
                val optTint = permissionTintFor(opt.id)
                DropdownMenuItem(
                    text = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                        ) {
                            Icon(permissionIconFor(opt.id), null, Modifier.size(16.dp), tint = optTint)
                            Text(opt.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    },
                    onClick = {
                        open = false
                        onSelect(opt.id)
                    },
                    trailingIcon = {
                        if (opt.id == selectedId) {
                            Icon(LodyIcons.Check, null, Modifier.size(LodyIconSize.sm), tint = colors.accentFg)
                        }
                    },
                )
            }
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
                        onValueChange = { next ->
                            val clean = next.trim()
                            custom = clean.take(8)
                        },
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
