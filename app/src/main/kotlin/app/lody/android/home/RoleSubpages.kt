package app.lody.android.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.*

// MARK: - Level 3: Searchable Model Picker

@Composable
internal fun RoleModelPickerPage(
    draft: RoleEditorDraft,
    machineId: String,
    onBack: () -> Unit,
) {
    val colors = LodyTheme.colors
    val target = draft.targets.firstOrNull { it.machineId == machineId }
    val selectors = remember(target, draft.capabilities) { target?.let { draft.selectorsFor(it) } }
    val models = selectors?.models.orEmpty()
    val selectedId = selectors?.selectedModelId
    val unsupportedPinned = selectedId?.takeIf { id -> id.isNotBlank() && models.none { it.id == id } }
    var query by remember { mutableStateOf("") }
    val showSearch = models.size > 6
    val filtered = remember(models, query) {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) models
        else models.filter { it.name.lowercase().contains(needle) || it.id.lowercase().contains(needle) }
    }

    ProviderSubpageScaffold(
        title = stringResource(R.string.roles_model),
        onBack = onBack,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().imePadding(),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + LodySpacing.sm,
                bottom = padding.calculateBottomPadding() + LodySpacing.xxl,
            ),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.lg),
        ) {
            if (showSearch) {
                item(key = "search") {
                    RoleSearchCapsule(
                        query = query,
                        placeholder = stringResource(R.string.roles_search_models),
                        onQueryChange = { query = it },
                        modifier = Modifier.padding(horizontal = LodyLayout.screenPaddingX),
                    )
                }
            }
            if (unsupportedPinned != null && query.isBlank()) {
                item(key = "unsupported") {
                    ProviderCardGroup {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = LodySize.listRow)
                                .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                        ) {
                            Icon(LodyIcons.Alert, null, Modifier.size(LodyIconSize.md), tint = colors.warningDefault)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    unsupportedPinned,
                                    style = LodyTheme.typography.body,
                                    color = colors.warningDefault,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Icon(LodyIcons.Check, null, Modifier.size(LodyIconSize.sm), tint = colors.warningDefault)
                        }
                    }
                }
            }
            if (filtered.isNotEmpty()) {
                item(key = "models") {
                    ProviderCardGroup {
                        filtered.forEachIndexed { index, model ->
                            val isSelected = model.id == selectedId
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = LodySize.listRow)
                                    .clickable(role = Role.RadioButton) {
                                        draft.selectModel(model.id, machineId)
                                        onBack()
                                    }
                                    .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                            ) {
                                Icon(
                                    LodyIcons.Cpu,
                                    null,
                                    Modifier.size(LodyIconSize.md),
                                    tint = if (isSelected) colors.accentFg else colors.iconSecondary,
                                )
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        model.name,
                                        style = LodyTheme.typography.body.copy(
                                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        ),
                                        color = colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (model.id != model.name) {
                                        Text(
                                            model.id,
                                            style = LodyTheme.typography.caption.copy(fontFamily = FontFamily.Monospace),
                                            color = colors.textTertiary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                if (isSelected) {
                                    Icon(
                                        LodyIcons.Check,
                                        stringResource(R.string.settings_agent_selected),
                                        Modifier.size(LodyIconSize.sm),
                                        tint = colors.accentFg,
                                    )
                                }
                            }
                            if (index < filtered.lastIndex) ProviderCardDivider()
                        }
                    }
                }
            } else if (query.isNotBlank()) {
                item(key = "no-results") {
                    Box(
                        Modifier.fillMaxWidth().padding(vertical = LodySpacing.xl),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            stringResource(R.string.roles_no_results),
                            style = LodyTheme.typography.subhead,
                            color = colors.textSecondary,
                        )
                    }
                }
            }
        }
    }
}

// MARK: - Level 3: Searchable Agent Picker

@Composable
internal fun RoleAgentPickerPage(
    draft: RoleEditorDraft,
    machineId: String,
    onBack: () -> Unit,
) {
    val colors = LodyTheme.colors
    val target = draft.targets.firstOrNull { it.machineId == machineId }
    val agents = remember(draft.agents, machineId) { draft.agentsOn(machineId) }
    var query by remember { mutableStateOf("") }
    val showSearch = agents.size > 6
    val filtered = remember(agents, query) {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) agents
        else agents.filter {
            it.name.lowercase().contains(needle) ||
                it.agentType.orEmpty().lowercase().contains(needle)
        }
    }

    ProviderSubpageScaffold(
        title = stringResource(R.string.roles_agent),
        onBack = onBack,
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().imePadding(),
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding() + LodySpacing.sm,
                bottom = padding.calculateBottomPadding() + LodySpacing.xxl,
            ),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.lg),
        ) {
            if (showSearch) {
                item(key = "search") {
                    RoleSearchCapsule(
                        query = query,
                        placeholder = stringResource(R.string.roles_search_agents),
                        onQueryChange = { query = it },
                        modifier = Modifier.padding(horizontal = LodyLayout.screenPaddingX),
                    )
                }
            }
            if (filtered.isNotEmpty()) {
                item(key = "agents") {
                    ProviderCardGroup {
                        filtered.forEachIndexed { index, agent ->
                            val isSelected = agent.id == target?.agentConfigId
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = LodySize.listRow)
                                    .clickable(role = Role.RadioButton) {
                                        draft.selectAgent(agent, machineId)
                                        onBack()
                                    }
                                    .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                            ) {
                                Box(
                                    Modifier
                                        .size(32.dp)
                                        .clip(RoundedCornerShape(LodyRadius.sm))
                                        .background(if (isSelected) colors.accentSubtle else colors.fillTertiary),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    AgentMark(
                                        cliType = agent.cliType,
                                        agentType = agent.agentType,
                                        tint = if (isSelected) colors.accentFg else colors.textPrimary,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Text(
                                    agent.name,
                                    Modifier.weight(1f),
                                    style = LodyTheme.typography.body.copy(
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    ),
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (isSelected) {
                                    Icon(
                                        LodyIcons.Check,
                                        stringResource(R.string.settings_agent_selected),
                                        Modifier.size(LodyIconSize.sm),
                                        tint = colors.accentFg,
                                    )
                                }
                            }
                            if (index < filtered.lastIndex) ProviderCardDivider()
                        }
                    }
                }
            } else if (query.isNotBlank()) {
                item(key = "no-results") {
                    Box(
                        Modifier.fillMaxWidth().padding(vertical = LodySpacing.xl),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            stringResource(R.string.roles_no_results),
                            style = LodyTheme.typography.subhead,
                            color = colors.textSecondary,
                        )
                    }
                }
            }
        }
    }
}

// MARK: - Level 3: Full-Screen Instructions / Prompt Editor

@Composable
internal fun RolePromptEditorPage(
    draft: RoleEditorDraft,
    editable: Boolean,
    onBack: () -> Unit,
) {
    val colors = LodyTheme.colors
    val clipboard = LocalClipboardManager.current
    val hasText = draft.promptPrefix.isNotBlank()

    ProviderSubpageScaffold(
        title = stringResource(R.string.roles_prompt),
        onBack = onBack,
        actions = {
            if (hasText) {
                LodyRoundGlassButton(
                    icon = LodyIcons.Copy,
                    contentDescription = stringResource(R.string.chat_image_copy),
                    onClick = { clipboard.setText(AnnotatedString(draft.promptPrefix)) },
                    visualSize = LodySize.controlMd,
                    fillAlpha = LodyOpacity.glassControlFill,
                )
            }
            if (editable && hasText) {
                LodyRoundGlassButton(
                    icon = LodyIcons.Trash,
                    contentDescription = stringResource(R.string.settings_agent_clear),
                    onClick = { draft.promptPrefix = "" },
                    visualSize = LodySize.controlMd,
                    fillAlpha = LodyOpacity.glassControlFill,
                )
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.sm),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(LodyRadius.lg))
                    .background(colors.bgRaised)
                    .padding(LodySpacing.lg),
            ) {
                if (draft.promptPrefix.isEmpty()) {
                    Text(
                        stringResource(R.string.roles_prompt_hint),
                        style = LodyTheme.typography.body,
                        color = colors.textPlaceholder,
                    )
                }
                BasicTextField(
                    value = draft.promptPrefix,
                    onValueChange = { if (it.length <= 32000) draft.promptPrefix = it },
                    enabled = editable,
                    textStyle = LodyTheme.typography.body.copy(
                        color = if (editable) colors.textPrimary else colors.textSecondary,
                    ),
                    cursorBrush = SolidColor(colors.accentFg),
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = LodySpacing.xs),
                horizontalArrangement = Arrangement.End,
            ) {
                Text(
                    "${draft.promptPrefix.length} / 32,000",
                    style = LodyTheme.typography.caption.copy(fontFamily = FontFamily.Monospace),
                    color = colors.textTertiary,
                )
            }
        }
    }
}
