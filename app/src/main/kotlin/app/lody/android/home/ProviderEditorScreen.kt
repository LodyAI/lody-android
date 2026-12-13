package app.lody.android.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.*
import app.lody.android.runtime.*

/**
 * Level 2B: Clean, icon-led provider configuration screen. Short text values use direct inline
 * inputs; deeper settings push focused Level 3 subpages via the Agent back stack.
 */
@Composable
internal fun ProviderEditorScreen(
    draft: ProviderDraftState,
    catalog: List<ProviderCatalogEntry>,
    canManage: Boolean,
    canChange: Boolean,
    busy: Boolean,
    error: String?,
    quotas: List<UsageQuota>,
    canOperateOfflineCloud: Boolean = false,
    onBack: () -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
    onRefreshModels: () -> Unit,
    onOpenUsage: () -> Unit,
    onOpenSignIn: () -> Unit,
    onOpenTitleGen: () -> Unit,
    onOpenPrompt: () -> Unit,
    onOpenEnvironment: () -> Unit,
) {
    val colors = LodyTheme.colors
    val manageable = !draft.isReadOnly
    // Refreshing and signing in need only ownership; changing configuration also needs the machine to accept it.
    val operable = canManage && manageable && !busy && !draft.detailLoading && !draft.detailFailed
    val editable = operable && canChange
    val canOperate = operable && (draft.machine.online || canOperateOfflineCloud) && !draft.isNew
    val canSave = editable && draft.isValid && draft.hasChanges && (draft.isNew || draft.detail != null)

    val modelLabel = stringResource(R.string.settings_agent_model)
    val modeLabel = stringResource(R.string.settings_agent_mode)
    val enabledLabel = stringResource(R.string.settings_agent_enabled)
    val disabledLabel = stringResource(R.string.settings_agent_disabled)

    val displayName = draft.name.trim().ifBlank { draft.selected?.name ?: draft.agentType }
    val typeBadge = draft.selected?.name?.takeIf { it != displayName }
        ?: draft.base?.let { providerKind(it, catalog) }?.takeIf { it != displayName }

    ProviderSubpageScaffold(
        title = displayName,
        onBack = onBack,
        actions = {
            if (manageable) {
                LodyRoundGlassButton(
                    icon = LodyIcons.Check,
                    contentDescription = stringResource(R.string.settings_agent_save),
                    onClick = onSave,
                    enabled = canSave,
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
                .verticalScroll(rememberScrollState())
                .padding(top = LodySpacing.xs, bottom = LodySpacing.xxl),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.lg),
        ) {
            if (busy || draft.detailLoading) {
                LinearProgressIndicator(
                    Modifier.fillMaxWidth().padding(horizontal = LodyLayout.screenPaddingX).clip(RoundedCornerShape(LodyRadius.full)),
                    color = colors.accentFg,
                    trackColor = colors.fillTertiary,
                )
            }

            // 1. Identity & Status Header Card
            ProviderHeaderCard(
                displayName = displayName,
                typeBadge = typeBadge,
                draft = draft,
                quotas = quotas,
                canRefresh = canOperate && !draft.refreshingModels,
                onRefresh = onRefreshModels,
                onStatusTap = {
                    if (draft.authRequired && draft.supportsAuthentication) onOpenSignIn()
                },
                onQuotaTap = onOpenUsage,
            )

            if (error != null) {
                Text(
                    providerError(error),
                    Modifier.padding(horizontal = LodyLayout.screenPaddingX),
                    style = LodyTheme.typography.footnote,
                    color = colors.dangerDefault,
                )
            } else if (draft.detailFailed) {
                Text(
                    stringResource(R.string.settings_agent_load_failed),
                    Modifier.padding(horizontal = LodyLayout.screenPaddingX),
                    style = LodyTheme.typography.footnote,
                    color = colors.dangerDefault,
                )
            }

            // 2. Basics (direct inline input!)
            ProviderCardGroup {
                ProviderInlineInputRow(
                    label = stringResource(R.string.settings_agent_name),
                    icon = LodyIcons.Edit,
                    value = draft.name,
                    onValueChange = { if (it.length <= 200) draft.name = it },
                    placeholder = stringResource(R.string.settings_agent_name_placeholder),
                    enabled = editable,
                )
            }

            // 2B. Custom ACP Launch Command (single-line matching Web)
            if (draft.isCustom) {
                ProviderCardGroup(stringResource(R.string.settings_agent_custom)) {
                    ProviderInlineInputRow(
                        label = stringResource(R.string.settings_agent_command),
                        icon = LodyIcons.Terminal,
                        value = draft.commandLine,
                        onValueChange = { if (it.length <= 4096) draft.commandLine = it },
                        placeholder = "npx -y my-acp-agent --flag",
                        enabled = editable,
                        monospace = true,
                    )
                }
            }

            // 3. Connection & Account
            val showPresetModes = (draft.preset?.modes?.size ?: 0) >= 2
            val showCodexCreate = draft.showsCodex && draft.isNew
            val showCodexLocked = draft.showsCodex && !draft.isNew && draft.hasIsolatedCodex
            val clusterEndpoints = draft.activePresetMode?.endpoints.orEmpty()
            val showEndpointInput = (draft.isDeepSeek && draft.deepSeekCustomEndpoint) ||
                (draft.activePresetMode?.customEndpoint == true) ||
                (draft.showsCodex && draft.isNew && draft.codexMode == "api-key")
            val showSignIn = draft.supportsAuthentication
            val showAccountGroup = showPresetModes || draft.isDeepSeek || showCodexCreate || showCodexLocked ||
                draft.hasCredentials || showSignIn

            if (showAccountGroup) {
                ProviderCardGroup(stringResource(R.string.settings_agent_account)) {
                    var needsDivider = false
                    @Composable fun divider() {
                        if (needsDivider) ProviderCardDivider()
                        needsDivider = true
                    }

                    if (showPresetModes) {
                        divider()
                        val preset = draft.preset!!
                        ProviderSegmentedRow(
                            label = stringResource(R.string.settings_agent_mode),
                            icon = LodyIcons.Settings,
                            options = preset.modes.map { it.id to it.name },
                            selectedId = draft.activePresetMode?.id.orEmpty(),
                            enabled = editable,
                        ) { nextId ->
                            draft.presetModeId = nextId
                            draft.endpointValue = null
                            draft.credentialDraft = ""
                            draft.presetChanged = true
                        }
                    }

                    if (draft.isDeepSeek) {
                        divider()
                        ProviderSegmentedRow(
                            label = stringResource(R.string.settings_agent_endpoint),
                            icon = LodyIcons.Compass,
                            options = listOf(
                                "official" to stringResource(R.string.settings_agent_endpoint_official),
                                "custom" to stringResource(R.string.settings_agent_endpoint_custom),
                            ),
                            selectedId = if (draft.deepSeekCustomEndpoint) "custom" else "official",
                            enabled = editable,
                        ) { picked ->
                            draft.deepSeekCustomEndpoint = picked == "custom"
                            draft.deepSeekEndpointChanged = true
                            if (!draft.deepSeekCustomEndpoint) {
                                draft.endpointValue = DEEPSEEK_OFFICIAL_URL
                            } else if (draft.endpointValue == DEEPSEEK_OFFICIAL_URL) {
                                draft.endpointValue = ""
                            }
                        }
                    }

                    if (showCodexCreate) {
                        divider()
                        ProviderSegmentedRow(
                            label = stringResource(R.string.settings_agent_auth_method),
                            icon = LodyIcons.Key,
                            options = listOf("chatgpt" to "ChatGPT", "api-key" to stringResource(R.string.settings_agent_api_key_short)),
                            selectedId = draft.codexMode,
                            enabled = editable,
                        ) { draft.codexMode = it }
                    }

                    if (showCodexLocked) {
                        divider()
                        ProviderNavRow(
                            title = stringResource(R.string.settings_agent_auth_method),
                            icon = LodyIcons.Key,
                            badge = if (draft.codexMode == "api-key") stringResource(R.string.settings_agent_api_key_short) else "ChatGPT",
                            badgeIcon = LodyIcons.Lock,
                            showChevron = false,
                            onClick = null,
                        )
                    }

                    if (draft.hasCredentials) {
                        divider()
                        val (badgeText, badgeIcon, badgeTone) = when {
                            draft.credentialDraft.isNotEmpty() -> Triple(stringResource(R.string.settings_agent_env_new), LodyIcons.Edit, ProviderBadgeTone.Accent)
                            draft.hasSavedCredential -> Triple(stringResource(R.string.settings_agent_set), LodyIcons.Lock, ProviderBadgeTone.Success)
                            else -> Triple(stringResource(R.string.settings_agent_required), null, ProviderBadgeTone.Warning)
                        }
                        val placeholder = draft.activePresetMode?.tokenPrefix?.let { "$it…" } ?: "sk-…"
                        ProviderInlineInputRow(
                            label = stringResource(R.string.settings_agent_api_key_short),
                            icon = LodyIcons.Key,
                            value = draft.credentialDraft,
                            onValueChange = { if (it.length <= 32000) draft.credentialDraft = it },
                            placeholder = placeholder,
                            enabled = editable,
                            monospace = true,
                            secret = true,
                            badge = badgeText,
                            badgeIcon = badgeIcon,
                            badgeTone = badgeTone,
                        )
                    }

                    if (draft.hasCredentials && clusterEndpoints.isNotEmpty()) {
                        divider()
                        ProviderChoiceRow(
                            label = stringResource(R.string.settings_agent_endpoint),
                            icon = LodyIcons.Link,
                            value = draft.currentEndpointText,
                            choices = clusterEndpoints.map { ProviderChoice(it.url, it.name) },
                            enabled = editable,
                            placeholder = stringResource(R.string.settings_agent_not_set),
                        ) { nextUrl ->
                            draft.presetChanged = true
                            draft.endpointValue = nextUrl
                        }
                    }

                    if (showEndpointInput) {
                        divider()
                        ProviderInlineInputRow(
                            label = stringResource(R.string.settings_agent_endpoint),
                            icon = LodyIcons.Link,
                            value = if (draft.showsCodex) draft.codexUrl else draft.currentEndpointText,
                            onValueChange = { next ->
                                if (next.length <= 2048) {
                                    if (draft.showsCodex) {
                                        draft.codexUrl = next
                                    } else {
                                        draft.endpointValue = next
                                        if (draft.isDeepSeek) draft.deepSeekEndpointChanged = true
                                        else draft.presetChanged = true
                                    }
                                }
                            },
                            placeholder = "https://",
                            enabled = editable,
                            monospace = true,
                            isUrl = true,
                        )
                    }

                    if (showSignIn) {
                        divider()
                        ProviderNavRow(
                            title = stringResource(R.string.settings_agent_account),
                            icon = LodyIcons.Key,
                            value = if (draft.authRequired) null else stringResource(R.string.settings_agent_reauthenticate),
                            badge = if (draft.authRequired) stringResource(R.string.settings_agent_sign_in) else null,
                            badgeIcon = if (draft.authRequired) LodyIcons.Key else null,
                            badgeTone = ProviderBadgeTone.Warning,
                            enabled = canOperate,
                            onClick = onOpenSignIn,
                        )
                    }
                }
            }

            // 4. Configuration (Level 3 subpages; unset rows stay blank — no synthetic default labels)
            ProviderCardGroup(stringResource(R.string.settings_agent_configuration)) {
                var needsDivider = false
                @Composable fun divider() {
                    if (needsDivider) ProviderCardDivider()
                    needsDivider = true
                }

                if (draft.showsTitleGeneration(modelLabel, modeLabel)) {
                    divider()
                    val summary = draft.titleSummary(modelLabel, modeLabel, enabledLabel, disabledLabel)
                    ProviderNavRow(
                        title = stringResource(R.string.settings_agent_title_generation),
                        icon = LodyIcons.Sparkles,
                        value = summary,
                        enabled = editable || summary != null,
                        onClick = onOpenTitleGen,
                    )
                }

                divider()
                val hasPrompt = draft.prompt.isNotBlank()
                ProviderNavRow(
                    title = stringResource(R.string.settings_agent_custom_prompt),
                    icon = LodyIcons.FileText,
                    badge = if (hasPrompt) stringResource(R.string.settings_agent_set) else null,
                    enabled = editable || hasPrompt,
                    onClick = onOpenPrompt,
                )

                divider()
                val envCount = draft.effectiveEnvCount
                ProviderNavRow(
                    title = stringResource(R.string.settings_agent_env),
                    icon = LodyIcons.Settings,
                    badge = if (envCount > 0) "$envCount" else null,
                    badgeTone = if (draft.envHasPendingChanges) ProviderBadgeTone.Accent else ProviderBadgeTone.Neutral,
                    enabled = editable || envCount > 0,
                    onClick = onOpenEnvironment,
                )
            }

            // 5. Danger zone
            if (!draft.isNew && manageable && draft.machine.agentBlock == null) {
                ProviderCardGroup {
                    ProviderNavRow(
                        title = stringResource(R.string.settings_agent_delete),
                        icon = LodyIcons.Trash,
                        destructive = true,
                        showChevron = false,
                        enabled = !busy,
                        onClick = onDelete,
                    )
                }
            }
        }
    }
}

@Composable
private fun ProviderHeaderCard(
    displayName: String,
    typeBadge: String?,
    draft: ProviderDraftState,
    quotas: List<UsageQuota>,
    canRefresh: Boolean,
    onRefresh: () -> Unit,
    onStatusTap: () -> Unit,
    onQuotaTap: () -> Unit,
) {
    val colors = LodyTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = LodyLayout.screenPaddingX)
            .clip(RoundedCornerShape(LodyRadius.lg))
            .background(colors.bgRaised)
            .padding(LodySpacing.lg),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
        ) {
            Box(
                Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(LodyRadius.md))
                    .background(colors.fillTertiary),
                contentAlignment = Alignment.Center,
            ) {
                AgentMark(draft.cliType, draft.agentType, colors.textPrimary, Modifier.size(26.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(LodySpacing.xxs)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    Text(
                        displayName,
                        Modifier.weight(1f, fill = false),
                        style = LodyTheme.typography.headline,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!typeBadge.isNullOrBlank()) {
                        ProviderPill(typeBadge)
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                ) {
                    PresenceDot(draft.machine.online)
                    Icon(machineIcon(draft.machine), null, Modifier.size(13.dp), tint = colors.iconSecondary)
                    Text(
                        draft.machine.name.ifBlank { draft.machine.id },
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (draft.machine.readOnly && (draft.machine.agentBlock ?: "not-owner") == "not-owner") {
                        Icon(LodyIcons.Lock, null, Modifier.size(12.dp), tint = colors.iconTertiary)
                    }
                }
            }
        }

        if (!draft.isNew && quotas.isNotEmpty()) {
            ProviderQuotaLine(quotas, onClick = onQuotaTap)
        }

        if (!draft.isNew) {
            HorizontalDivider(thickness = androidx.compose.ui.unit.Dp.Hairline, color = colors.borderSubtle)
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
            ) {
                Row(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(LodyRadius.sm))
                        .clickable(role = Role.Button, onClick = onStatusTap)
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
                ) {
                    when {
                        draft.refreshingModels -> {
                            CircularProgressIndicator(Modifier.size(14.dp), color = colors.accentFg, strokeWidth = 2.dp)
                            val label = if (draft.refreshTotal > 0) "${draft.refreshIndex}/${draft.refreshTotal} · ${draft.refreshModelName}"
                            else stringResource(R.string.settings_agent_refreshing)
                            Text(label, style = LodyTheme.typography.footnote.copy(fontWeight = FontWeight.Medium), color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        draft.authRequired -> {
                            Icon(LodyIcons.Key, null, Modifier.size(14.dp), tint = colors.warningDefault)
                            Text(stringResource(R.string.settings_agent_sign_in), style = LodyTheme.typography.footnote.copy(fontWeight = FontWeight.Medium), color = colors.warningDefault)
                        }
                        !draft.refreshError.isNullOrBlank() -> {
                            Icon(LodyIcons.Alert, null, Modifier.size(14.dp), tint = colors.dangerDefault)
                            Text(draft.refreshError!!, style = LodyTheme.typography.footnote.copy(fontWeight = FontWeight.Medium), color = colors.dangerDefault, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        draft.capabilities.models.isNotEmpty() -> {
                            Icon(LodyIcons.StateDone, null, Modifier.size(14.dp), tint = colors.successDefault)
                            Text(
                                stringResource(R.string.settings_agent_models_count, draft.capabilities.models.size),
                                style = LodyTheme.typography.footnote.copy(fontWeight = FontWeight.Medium),
                                color = colors.textSecondary,
                            )
                        }
                        else -> {
                            Icon(LodyIcons.Sparkles, null, Modifier.size(14.dp), tint = colors.iconTertiary)
                            Text(stringResource(R.string.settings_agent_tap_to_refresh), style = LodyTheme.typography.footnote, color = colors.textTertiary)
                        }
                    }
                }
                if (!draft.isReadOnly && draft.machine.online) {
                    Box(
                        Modifier
                            .clip(CircleShape)
                            .background(colors.accentSubtle)
                            .clickable(enabled = canRefresh, role = Role.Button, onClick = onRefresh)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            LodyIcons.Refresh,
                            stringResource(R.string.settings_agent_refresh_models),
                            Modifier.size(15.dp),
                            tint = if (canRefresh) colors.accentFg else colors.iconDisabled,
                        )
                    }
                }
            }
            if (draft.refreshingModels && draft.refreshTotal > 0) {
                LinearProgressIndicator(
                    progress = { draft.refreshIndex.toFloat() / draft.refreshTotal.coerceAtLeast(1) },
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(LodyRadius.full)),
                    color = colors.accentFg,
                    trackColor = colors.fillTertiary,
                )
            }
        }
    }
}

internal fun machineIcon(machine: ProviderMachine) = when {
    machine.os.lowercase().contains("linux") -> LodyIcons.Server
    machine.name.lowercase().contains("macbook") -> LodyIcons.Machine
    else -> LodyIcons.Desktop
}

/** The provider's kind for its row subtitle: catalog name, "Custom", or the agent type. */
@Composable
internal fun providerKind(provider: AgentProvider, catalog: List<ProviderCatalogEntry>): String =
    if (provider.cliType == "custom") stringResource(R.string.settings_agent_kind_custom)
    else catalog.find { it.cliType == provider.cliType && it.agentType == provider.agentType }?.name ?: provider.agentType
