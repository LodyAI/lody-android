package app.lody.android.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.*
import app.lody.android.runtime.*

// MARK: - Level 2A: Searchable Grouped Type Picker (Built-in / ACP Providers / Custom; Presets omitted matching Web)

@Composable
internal fun ProviderTypePickerScreen(
    options: List<ProviderCatalogEntry>,
    onSelect: (ProviderCatalogEntry) -> Unit,
    onBack: () -> Unit,
) {
    val colors = LodyTheme.colors
    var query by remember { mutableStateOf("") }
    val creationOptions = remember(options) {
        options.filter { it.presetId == null && !(it.cliType == "builtin" && it.agentType == "sorbet") }
    }
    val filtered = remember(creationOptions, query) {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) creationOptions
        else creationOptions.filter { it.name.lowercase().contains(needle) || it.agentType.lowercase().contains(needle) }
    }
    val builtins = remember(filtered) { filtered.filter { it.cliType == "builtin" } }
    val registry = remember(filtered) { filtered.filter { it.cliType == "registry" } }
    val custom = remember(filtered) { filtered.filter { it.cliType == "custom" } }

    ProviderSubpageScaffold(title = stringResource(R.string.settings_agent_add), onBack = onBack) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.sm)
                    .clip(RoundedCornerShape(LodyRadius.md))
                    .background(colors.fillTertiary)
                    .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
            ) {
                Icon(LodyIcons.Search, null, Modifier.size(LodyIconSize.sm), tint = colors.iconSecondary)
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) {
                        Text(stringResource(R.string.settings_agent_search_placeholder), style = LodyTheme.typography.body, color = colors.textPlaceholder)
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = LodyTheme.typography.body.copy(color = colors.textPrimary),
                        cursorBrush = SolidColor(colors.accentFg),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (query.isNotEmpty()) {
                    Icon(
                        LodyIcons.Close,
                        stringResource(R.string.settings_agent_clear),
                        Modifier.size(LodyIconSize.sm).clickable(role = Role.Button) { query = "" },
                        tint = colors.iconTertiary,
                    )
                }
            }
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = LodySpacing.sm, bottom = LodySpacing.xxl),
                verticalArrangement = Arrangement.spacedBy(LodySpacing.lg),
            ) {
                if (builtins.isNotEmpty()) {
                    item(key = "group-builtin") {
                        TypePickerGroup(stringResource(R.string.settings_agent_group_builtin), builtins, onSelect)
                    }
                }
                if (registry.isNotEmpty()) {
                    item(key = "group-registry") {
                        TypePickerGroup(stringResource(R.string.settings_agent_group_registry), registry, onSelect)
                    }
                }
                if (custom.isNotEmpty()) {
                    item(key = "group-custom") {
                        TypePickerGroup(stringResource(R.string.settings_agent_group_custom), custom, onSelect)
                    }
                }
                if (filtered.isEmpty()) {
                    item(key = "empty") {
                        Box(Modifier.fillMaxWidth().padding(LodySpacing.xxl), contentAlignment = Alignment.Center) {
                            Text(stringResource(R.string.settings_agent_no_matching_types), style = LodyTheme.typography.body, color = colors.textSecondary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TypePickerGroup(
    header: String,
    items: List<ProviderCatalogEntry>,
    onSelect: (ProviderCatalogEntry) -> Unit,
) {
    val colors = LodyTheme.colors
    ProviderCardGroup(header) {
        items.forEachIndexed { index, entry ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = LodySize.listRow)
                    .clickable(role = Role.Button) { onSelect(entry) }
                    .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
            ) {
                Box(
                    Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(LodyRadius.sm))
                        .background(colors.fillTertiary),
                    contentAlignment = Alignment.Center,
                ) {
                    AgentMark(entry.cliType, entry.agentType, colors.textPrimary, Modifier.size(18.dp))
                }
                Text(
                    entry.name,
                    Modifier.weight(1f),
                    style = LodyTheme.typography.body,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(LodyIcons.Forward, null, Modifier.size(LodyIconSize.sm), tint = colors.iconTertiary)
            }
            if (index < items.lastIndex) ProviderCardDivider()
        }
    }
}

// MARK: - Level 3: Title Generation

@Composable
internal fun ProviderTitleGenScreen(
    draft: ProviderDraftState,
    editable: Boolean,
    onBack: () -> Unit,
) {
    val modelLabel = stringResource(R.string.settings_agent_model)
    val modeLabel = stringResource(R.string.settings_agent_mode)
    val enabledLabel = stringResource(R.string.settings_agent_enabled)
    val disabledLabel = stringResource(R.string.settings_agent_disabled)
    val clearLabel = stringResource(R.string.settings_agent_clear)
    val options = remember(draft.capabilities, modelLabel, modeLabel) { draft.titleOptions(modelLabel, modeLabel) }

    ProviderSubpageScaffold(title = stringResource(R.string.settings_agent_title_generation), onBack = onBack) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(top = LodySpacing.sm, bottom = LodySpacing.xxl),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.lg),
        ) {
            if (options.isNotEmpty()) {
                ProviderCardGroup {
                    options.forEachIndexed { index, option ->
                        val isBool = option.type == "boolean"
                        val currentValue: String = when (val raw = draft.titleValues[option.id]) {
                            is Boolean -> if (raw) "true" else "false"
                            is String -> raw
                            else -> ""
                        }
                        val baseChoices = if (isBool) {
                            listOf(ProviderChoice("true", enabledLabel), ProviderChoice("false", disabledLabel))
                        } else {
                            option.choices
                        }
                        val choices = if (currentValue.isNotEmpty()) {
                            listOf(ProviderChoice("__clear__", clearLabel)) + baseChoices
                        } else {
                            baseChoices
                        }
                        ProviderChoiceRow(
                            label = option.name,
                            icon = if (option.id == "model") LodyIcons.Cpu else LodyIcons.Sparkles,
                            value = currentValue,
                            choices = choices,
                            enabled = editable,
                            placeholder = "—",
                        ) { picked ->
                            draft.titleValues = when {
                                picked == "__clear__" -> draft.titleValues - option.id
                                isBool -> draft.titleValues + (option.id to (picked == "true"))
                                else -> draft.titleValues + (option.id to picked)
                            }
                            draft.titleChanged = true
                        }
                        if (index < options.lastIndex) ProviderCardDivider()
                    }
                }
            }
            if (editable && draft.titleValues.isNotEmpty()) {
                ProviderCardGroup {
                    ProviderNavRow(
                        title = clearLabel,
                        icon = LodyIcons.Trash,
                        destructive = true,
                        showChevron = false,
                        onClick = {
                            draft.titleValues = emptyMap()
                            draft.titleChanged = true
                        },
                    )
                }
            }
        }
    }
}

// MARK: - Level 3: Shared Prompt Editor

@Composable
internal fun SettingsPromptEditorPage(
    title: String,
    value: String,
    placeholder: String,
    editable: Boolean,
    limit: Int = 32000,
    showCounter: Boolean = false,
    onValueChange: (String) -> Unit,
    onBack: () -> Unit,
) {
    val colors = LodyTheme.colors
    val clipboard = LocalClipboardManager.current
    val hasText = value.isNotBlank()
    ProviderSubpageScaffold(
        title = title,
        onBack = onBack,
        actions = {
            if (hasText) {
                LodyRoundGlassButton(
                    icon = LodyIcons.Copy,
                    contentDescription = stringResource(R.string.chat_image_copy),
                    onClick = { clipboard.setText(AnnotatedString(value)) },
                    visualSize = LodySize.controlMd,
                    fillAlpha = LodyOpacity.glassControlFill,
                )
            }
            if (editable && hasText) {
                LodyRoundGlassButton(
                    icon = LodyIcons.Trash,
                    contentDescription = stringResource(R.string.settings_agent_clear),
                    onClick = { onValueChange("") },
                    visualSize = LodySize.controlMd,
                    fillAlpha = LodyOpacity.glassControlFill,
                )
            }
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.sm),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(LodyRadius.lg))
                    .background(colors.bgRaised)
                    .padding(LodySpacing.lg),
            ) {
                if (value.isEmpty()) {
                    Text(
                        placeholder,
                        style = LodyTheme.typography.body,
                        color = colors.textPlaceholder,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = { if (it.length <= limit) onValueChange(it) },
                    enabled = editable,
                    textStyle = LodyTheme.typography.body.copy(color = if (editable) colors.textPrimary else colors.textSecondary),
                    cursorBrush = SolidColor(colors.accentFg),
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (showCounter) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = LodySpacing.xs),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Text(
                        "${value.length} / ${"%,d".format(limit)}",
                        style = LodyTheme.typography.caption.copy(fontFamily = FontFamily.Monospace),
                        color = colors.textTertiary,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ProviderPromptScreen(
    draft: ProviderDraftState,
    editable: Boolean,
    onBack: () -> Unit,
) {
    SettingsPromptEditorPage(
        title = stringResource(R.string.settings_agent_custom_prompt),
        value = draft.prompt,
        placeholder = stringResource(R.string.settings_agent_optional),
        editable = editable,
        onValueChange = { draft.prompt = it },
        onBack = onBack,
    )
}

// MARK: - Level 3 & 4: Environment Variables

@Composable
internal fun ProviderEnvListScreen(
    draft: ProviderDraftState,
    editable: Boolean,
    onOpenVar: (String?) -> Unit,
    onBack: () -> Unit,
) {
    val colors = LodyTheme.colors
    val keys = draft.visibleEnvKeys
    ProviderSubpageScaffold(
        title = stringResource(R.string.settings_agent_env),
        onBack = onBack,
        actions = {
            if (editable) {
                LodyRoundGlassButton(
                    icon = LodyIcons.Plus,
                    contentDescription = stringResource(R.string.settings_agent_env_add),
                    onClick = { onOpenVar(null) },
                    visualSize = LodySize.controlMd,
                    fillAlpha = LodyOpacity.glassControlFill,
                )
            }
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(top = LodySpacing.sm, bottom = LodySpacing.xxl),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.lg),
        ) {
            if (keys.isEmpty()) {
                ProviderCardGroup {
                    ProviderNavRow(
                        title = stringResource(R.string.settings_agent_env_empty),
                        icon = LodyIcons.Lock,
                        showChevron = false,
                        onClick = null,
                    )
                }
            } else {
                ProviderCardGroup {
                    keys.forEachIndexed { index, key ->
                        val (badgeRes, tone) = when {
                            !draft.envPatch.containsKey(key) -> R.string.settings_agent_env_stored to ProviderBadgeTone.Neutral
                            draft.envPatch[key] == null -> R.string.settings_agent_env_removed to ProviderBadgeTone.Destructive
                            key in draft.envKeys -> R.string.settings_agent_env_will_replace to ProviderBadgeTone.Warning
                            else -> R.string.settings_agent_env_new to ProviderBadgeTone.Accent
                        }
                        ProviderNavRow(
                            title = key,
                            icon = if (tone == ProviderBadgeTone.Destructive) LodyIcons.Trash else LodyIcons.Lock,
                            badge = stringResource(badgeRes),
                            badgeTone = tone,
                            showChevron = editable,
                            enabled = editable,
                            onClick = if (editable) ({ onOpenVar(key) }) else null,
                        )
                        if (index < keys.lastIndex) ProviderCardDivider()
                    }
                }
            }
            if (editable) {
                ProviderCardGroup {
                    ProviderNavRow(
                        title = stringResource(R.string.settings_agent_env_add),
                        icon = LodyIcons.Plus,
                        iconTint = colors.accentFg,
                        onClick = { onOpenVar(null) },
                    )
                }
            }
        }
    }
}

@Composable
internal fun ProviderEnvEditScreen(
    draft: ProviderDraftState,
    key: String?,
    onBack: () -> Unit,
) {
    val existing = key != null && key in draft.envKeys
    val initialMode = when {
        key == null -> "replace"
        !draft.envPatch.containsKey(key) -> "keep"
        draft.envPatch[key] == null -> "remove"
        else -> "replace"
    }
    var keyInput by remember(key) { mutableStateOf(key.orEmpty()) }
    var mode by remember(key) { mutableStateOf(initialMode) }
    var valueInput by remember(key) { mutableStateOf(key?.let { draft.envPatch[it] }.orEmpty()) }

    val validKey = key != null || (validEnvironmentKey(keyInput.trim()) && keyInput.trim() !in draft.protectedEnvKeys && keyInput.trim() !in draft.envKeys && keyInput.trim() !in draft.envPatch)
    val canCommit = validKey && (mode != "replace" || valueInput.isNotEmpty() || !existing || (key != null && draft.envPatch[key] != null))

    ProviderSubpageScaffold(
        title = key ?: stringResource(R.string.settings_agent_env_add),
        onBack = onBack,
        actions = {
            LodyRoundGlassButton(
                icon = LodyIcons.Check,
                contentDescription = stringResource(R.string.settings_agent_done),
                enabled = canCommit,
                onClick = {
                    val targetKey = key ?: keyInput.trim()
                    draft.envPatch = when (mode) {
                        "replace" -> draft.envPatch + (targetKey to valueInput)
                        "remove" -> if (targetKey in draft.envKeys) draft.envPatch + (targetKey to null) else draft.envPatch - targetKey
                        else -> draft.envPatch - targetKey
                    }
                    onBack()
                },
                visualSize = LodySize.controlMd,
                fillAlpha = LodyOpacity.glassControlFill,
            )
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(top = LodySpacing.sm, bottom = LodySpacing.xxl),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.lg),
        ) {
            ProviderCardGroup {
                if (key == null) {
                    ProviderInlineInputRow(
                        label = stringResource(R.string.settings_agent_env_key),
                        icon = LodyIcons.Edit,
                        value = keyInput,
                        onValueChange = { if (it.length <= 128) keyInput = it },
                        placeholder = "API_KEY",
                        monospace = true,
                    )
                    ProviderCardDivider()
                } else {
                    val options = buildList {
                        if (existing) add("keep" to stringResource(R.string.settings_agent_env_keep))
                        add("replace" to stringResource(R.string.settings_agent_env_replace))
                        add("remove" to stringResource(R.string.settings_agent_remove))
                    }
                    ProviderSegmentedRow(
                        label = stringResource(R.string.settings_agent_env_action),
                        icon = LodyIcons.Settings,
                        options = options,
                        selectedId = mode,
                        enabled = true,
                    ) { next ->
                        mode = next
                        if (next != "replace") valueInput = ""
                    }
                    if (mode == "replace") ProviderCardDivider()
                }
                if (mode == "replace") {
                    ProviderInlineInputRow(
                        label = stringResource(R.string.settings_agent_env_value),
                        icon = LodyIcons.Lock,
                        value = valueInput,
                        onValueChange = { if (it.length <= 32000) valueInput = it },
                        placeholder = "••••••••",
                        monospace = true,
                        secret = true,
                    )
                }
            }
        }
    }
}
