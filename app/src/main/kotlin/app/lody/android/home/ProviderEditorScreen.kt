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
    /** When the machine last read this provider's models and modes (epoch ms), if it has. */
    lastReadAt: Long? = null,
    /** A refresh of this provider started elsewhere (its list row) is still running. */
    refreshInFlight: Boolean = false,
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
                canRefresh = canOperate && !draft.refreshingModels && !refreshInFlight,
                lastReadAt = lastReadAt,
                onRefresh = onRefreshModels,
                onStatusTap = {
                    if (draft.authRequired && draft.supportsAuthentication) onOpenSignIn()
                },
                onQuotaTap = onOpenUsage,
            )

            if (AgentLogo.isLodyAgent(draft.cliType, draft.agentType)) {
                LodyFormNotice(
                    lines = listOf(stringResource(R.string.settings_agent_sorbet_unavailable)),
                    tone = LodyNoticeTone.Warning,
                    modifier = Modifier.padding(horizontal = LodyLayout.screenPaddingX),
                )
            }

            if (error != null) {
                Text(
                    providerError(error),
                    Modifier.padding(horizontal = LodyLayout.screenPaddingX),
                    style = LodyTheme.typography.footnote,
                    color = colors.dangerDefault,
                )
            } else if (draft.detailFailed) {
                // Each open re-reads the provider from its machine; after the bounded retries, name it as desktop does.
                Text(
                    stringResource(R.string.settings_agent_open_failed, draft.base?.name ?: displayName),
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
            val accountPolicy = draft.accountPolicy
            val selectablePolicy = accountPolicy == AccountPolicy.Codex || accountPolicy == AccountPolicy.ManagedOauth
            // A new plain built-in picks its account; once created the account stays fixed and shows read-only.
            val showAccountSelector = draft.isNew && selectablePolicy
            // Until the machine's copy loads the account is unknown; never guess "Machine default".
            val showAccountLocked = !draft.isNew && draft.detail != null && (selectablePolicy || draft.hasIsolatedAccount)
            val machineDefaultLabel = stringResource(R.string.settings_agent_account_machine_default)
            val customApiLabel = stringResource(R.string.settings_agent_codex_custom_api)
            val clusterEndpoints = draft.activePresetMode?.endpoints.orEmpty()
            val showEndpointInput = (draft.isDeepSeek && draft.deepSeekCustomEndpoint) ||
                (draft.activePresetMode?.customEndpoint == true) ||
                draft.isCodexApiKeyCreate
            val showSignIn = draft.supportsAuthentication
            val showAccountGroup = showPresetModes || draft.isDeepSeek || showAccountSelector || showAccountLocked ||
                draft.hasCredentials || showSignIn || draft.hasIsolatedAccount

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
                        val runConfigLabels = rememberRunConfigLabels()
                        ProviderSegmentedRow(
                            label = stringResource(R.string.settings_agent_mode),
                            icon = LodyIcons.Settings,
                            options = preset.modes.map { it.id to runConfigLabels.presetMode(it.id, it.name) },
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

                    if (showAccountSelector) {
                        divider()
                        val codex = accountPolicy == AccountPolicy.Codex
                        ProviderSegmentedRow(
                            label = stringResource(if (codex) R.string.settings_agent_codex_authentication else R.string.settings_agent_account_mode),
                            icon = LodyIcons.Key,
                            options = if (codex) {
                                listOf(AccountMode.DEFAULT to machineDefaultLabel, AccountMode.CHATGPT to "ChatGPT", AccountMode.API_KEY to customApiLabel)
                            } else {
                                listOf(AccountMode.DEFAULT to machineDefaultLabel, AccountMode.OAUTH to stringResource(R.string.settings_agent_account_new_isolated))
                            },
                            selectedId = draft.accountMode,
                            enabled = editable,
                        ) { draft.selectAccountMode(it) }
                    }

                    if (showAccountLocked) {
                        divider()
                        ProviderNavRow(
                            title = stringResource(R.string.settings_agent_account_mode),
                            icon = LodyIcons.Key,
                            badge = when (draft.accountMode) {
                                AccountMode.DEFAULT -> machineDefaultLabel
                                AccountMode.API_KEY -> customApiLabel
                                else -> stringResource(R.string.settings_agent_account_isolated)
                            },
                            badgeIcon = LodyIcons.Lock,
                            showChevron = false,
                            onClick = null,
                        )
                    }

                    if (draft.hasIsolatedAccount) {
                        divider()
                        ProviderSharedAssetsRow(
                            checked = draft.profileSharedAssets,
                            enabled = editable,
                        ) { checked ->
                            draft.profileSharedAssets = checked
                            draft.profileSharedAssetsChanged = true
                        }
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
                            value = if (draft.isCodexApiKeyCreate) draft.codexUrl else draft.currentEndpointText,
                            onValueChange = { next ->
                                if (next.length <= 2048) {
                                    if (draft.isCodexApiKeyCreate) {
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

            // 3B. Account notes (desktop agent-config-dialog): restricted agents, a shared machine login,
            // the fixed isolated account on edit, and the compliance reminder for isolated accounts.
            val accountNotes = buildList {
                if (accountPolicy == AccountPolicy.Restricted) {
                    val multi = draft.restrictedMultipleProviders
                    val note = when (draft.agentType) {
                        "antigravity" -> if (multi) R.string.settings_agent_account_restricted_multi_antigravity else R.string.settings_agent_account_restricted_antigravity
                        else -> if (multi) R.string.settings_agent_account_restricted_multi_kimi else R.string.settings_agent_account_restricted_kimi
                    }
                    add(stringResource(note) to multi)
                }
                if (draft.showsSharedDefaultWarning) add(stringResource(R.string.settings_agent_account_shared_default_warning) to true)
                if (!draft.isNew && draft.hasIsolatedAccount && draft.accountMode != AccountMode.API_KEY) {
                    add(stringResource(R.string.settings_agent_account_isolated_edit_note) to false)
                }
                if (draft.hasIsolatedAccount) add(stringResource(R.string.settings_agent_account_compliance_hint) to false)
            }
            accountNotes.forEach { (note, warning) ->
                if (warning) {
                    LodyFormNotice(
                        lines = listOf(note),
                        tone = LodyNoticeTone.Warning,
                        modifier = Modifier.padding(horizontal = LodyLayout.screenPaddingX),
                    )
                } else {
                    Text(
                        note,
                        Modifier.padding(horizontal = LodyLayout.screenPaddingX + LodySpacing.xs),
                        style = LodyTheme.typography.footnote,
                        color = colors.textSecondary,
                    )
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
    lastReadAt: Long?,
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
            ProviderQuotaLine(quotas, onClick = onQuotaTap, modifier = Modifier.fillMaxWidth())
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
                            else stringResource(R.string.settings_agent_refreshing_models)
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
            if (lastReadAt != null && !draft.refreshingModels) {
                Text(
                    stringResource(R.string.settings_agent_last_read, relativeReadTime(lastReadAt)),
                    style = LodyTheme.typography.caption,
                    color = colors.textTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (draft.refreshingModels && draft.refreshTotal > 0) {
                LodyLinearProgressIndicator(
                    progress = { draft.refreshIndex.toFloat() / draft.refreshTotal.coerceAtLeast(1) },
                    modifier = Modifier.fillMaxWidth(),
                    color = colors.accentFg,
                    trackColor = colors.fillTertiary,
                )
            }
        }
    }
}

/** "Share host skills and instruction files" switch for an isolated account. */
@Composable
private fun ProviderSharedAssetsRow(checked: Boolean, enabled: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val colors = LodyTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Icon(LodyIcons.Copy, null, Modifier.size(LodyIconSize.md), tint = if (enabled) colors.iconSecondary else colors.iconDisabled)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(LodySpacing.xxs)) {
            Text(
                stringResource(R.string.settings_agent_profile_shared_assets),
                style = LodyTheme.typography.body,
                color = if (enabled) colors.textPrimary else colors.textDisabled,
            )
            Text(
                stringResource(R.string.settings_agent_profile_shared_assets_hint),
                style = LodyTheme.typography.footnote,
                color = colors.textSecondary,
            )
        }
        LodySettingsSwitch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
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
