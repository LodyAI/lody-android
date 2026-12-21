package app.lody.android.create

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import app.lody.android.R
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.CreationCapability
import app.lody.android.runtime.CreationChoice
import app.lody.android.runtime.rememberRunConfigLabels

/**
 * One row of [RunConfigSheet]:
 * - [Select]: expandable option list (locked when the row displays a fixed/historical value).
 * - [Switch]: boolean toggle (e.g. Plan / Fast / dynamic boolean ACP config).
 */
internal sealed interface RunConfigRow {
    val id: String
    val label: String

    data class Select(
        override val id: String,
        override val label: String,
        val options: List<PickerOption>,
        val locked: Boolean = false,
        /** Known display label when the active value is not present in [options] (e.g. historical session value). */
        val valueLabel: String? = null,
        /** One action under the expanded options, set off by a divider (the Agent row's refresh). */
        val footer: RunConfigFooter? = null,
    ) : RunConfigRow

    data class Switch(
        override val id: String,
        override val label: String,
        val checked: Boolean,
    ) : RunConfigRow
}

/**
 * An action row under a [RunConfigRow.Select]'s options. While [running] it shows progress, names
 * its [status] and ignores taps; otherwise [status] reports the last outcome ([statusIsError]).
 */
internal data class RunConfigFooter(
    val title: String,
    val running: Boolean = false,
    val status: String? = null,
    val statusIsError: Boolean = false,
)

/** Typed user actions emitted by [ComposerRunConfigSheet] (shared by conversation and new-chat composers). */
internal sealed interface ComposerRunConfigAction {
    data class PickRole(val roleId: String?) : ComposerRunConfigAction
    data class PickAgent(val agentId: String) : ComposerRunConfigAction
    data class PickModel(val modelId: String) : ComposerRunConfigAction
    data class PickEffort(val effort: String) : ComposerRunConfigAction
    data class PickMode(val modeId: String) : ComposerRunConfigAction
    data class TogglePlan(val on: Boolean) : ComposerRunConfigAction
    data class ToggleFast(val on: Boolean) : ComposerRunConfigAction
    data class PickOption(val optionId: String, val value: String) : ComposerRunConfigAction
    data class ToggleOption(val optionId: String, val on: Boolean) : ComposerRunConfigAction
    /** Refresh the selected agent's models and modes on its computer. */
    data object RefreshAgent : ComposerRunConfigAction
}

/**
 * Shared run-config sheet for both conversation (`ChatScreen`) and new-chat (`CreateSessionScreen`)
 * composers.
 *
 * Invariant: never synthesizes an artificial "Default" / "默认" option or label; unresolved
 * fields render `"—"` via [RunConfigSheet]'s default `emptyLabel`, while real provider options
 * whose id/name happens to be `"default"` remain selectable.
 */
@Composable
internal fun ComposerRunConfigSheet(
    showRole: Boolean,
    roleItems: List<CreateSessionModel.RoleItem> = emptyList(),
    activeRoleId: String? = null,
    agentOptions: List<PickerOption>,
    agentLocked: Boolean,
    capability: CreationCapability?,
    modelId: String?,
    modelLabel: String?,
    effortId: String?,
    efforts: List<String>,
    modeId: String?,
    modeOptions: List<CreationChoice>,
    extraSelectValues: Map<String, String?>,
    planOn: Boolean?,
    fastOn: Boolean?,
    extraBooleans: Map<String, Boolean?>,
    title: String = stringResource(R.string.create_run_config),
    agentLabel: String? = null,
    modeLabel: String? = null,
    recents: List<PickerOption> = emptyList(),
    onRecent: (String) -> Unit = {},
    /** The selected agent's refresh at the foot of the Agent options; null hides it. */
    agentRefresh: RunConfigFooter? = null,
    onAction: (ComposerRunConfigAction) -> Unit,
) {
    val unavailableReasons = mapOf(
        CreateSessionModel.RoleUnavailable.Machine to stringResource(R.string.create_role_unavailable_machine),
        CreateSessionModel.RoleUnavailable.Agent to stringResource(R.string.create_role_unavailable_agent),
        CreateSessionModel.RoleUnavailable.Offline to stringResource(R.string.create_role_unavailable_offline),
    )
    val labels = rememberRunConfigLabels()
    val rows = buildList {
        if (showRole) {
            add(
                RunConfigRow.Select(
                    id = ROW_ROLE,
                    label = stringResource(R.string.create_role),
                    // An empty glyph keeps None's title in line with the Roles' emoji.
                    options = listOf(PickerOption(ROW_ROLE_NONE, stringResource(R.string.create_role_none), activeRoleId == null, emoji = "")) +
                        roleItems.map { item ->
                            PickerOption(
                                id = item.role.id,
                                title = item.role.name,
                                selected = item.role.id == activeRoleId,
                                subtitle = item.unavailable?.let { unavailableReasons.getValue(it) }.orEmpty(),
                                disabled = item.unavailable != null,
                                emoji = item.role.emoji,
                            )
                        },
                ),
            )
        }
        if (agentOptions.isNotEmpty()) {
            add(
                RunConfigRow.Select(
                    id = ROW_AGENT,
                    label = agentLabel ?: stringResource(R.string.create_agent),
                    options = agentOptions,
                    locked = agentLocked,
                    footer = agentRefresh,
                ),
            )
        }
        val models = capability?.models.orEmpty()
        val resolvedModelLabel = modelLabel ?: modelId?.let { id -> models.firstOrNull { it.id == id }?.name ?: id }
        if (models.isNotEmpty() || resolvedModelLabel != null) {
            add(
                RunConfigRow.Select(
                    id = ROW_MODEL,
                    label = stringResource(R.string.create_model),
                    options = models.map { PickerOption(it.id, it.name, it.id == modelId) },
                    locked = models.isEmpty(),
                    valueLabel = resolvedModelLabel,
                ),
            )
        }
        val resolvedEffortLabel = effortId?.let { capability?.effortLabel(it, labels) ?: labels.effort(it) }
        if (efforts.isNotEmpty() || resolvedEffortLabel != null) {
            add(
                RunConfigRow.Select(
                    id = ROW_EFFORT,
                    label = stringResource(R.string.create_effort),
                    options = efforts.map { PickerOption(it, capability?.effortLabel(it, labels) ?: labels.effort(it), it == effortId) },
                    locked = efforts.isEmpty(),
                    valueLabel = resolvedEffortLabel,
                ),
            )
        }
        val localizedModes = labels.modes(capability, modeOptions)
        val resolvedModeLabel = modeId?.let { id -> localizedModes.firstOrNull { it.id == id }?.name ?: labels.mode(capability, id, id) }
        if (modeOptions.isNotEmpty() || resolvedModeLabel != null) {
            add(
                RunConfigRow.Select(
                    id = ROW_MODE,
                    label = modeLabel?.takeIf { it.isNotBlank() } ?: stringResource(R.string.create_mode),
                    options = localizedModes.map { PickerOption(it.id, it.name, it.id == modeId) },
                    locked = modeOptions.isEmpty(),
                    valueLabel = resolvedModeLabel,
                ),
            )
        }
        capability?.extraSelectOptions.orEmpty().forEach { option ->
            val selected = extraSelectValues[option.id]
            val choices = labels.choices(capability, option)
            add(
                RunConfigRow.Select(
                    id = "$ROW_OPTION_PREFIX${option.id}",
                    label = labels.title(capability, option),
                    options = choices.map { PickerOption(it.id, it.name, it.id == selected) },
                    valueLabel = selected?.let { id -> choices.firstOrNull { it.id == id }?.name ?: id },
                ),
            )
        }
        planOn?.let { on ->
            add(RunConfigRow.Switch(ROW_PLAN, stringResource(R.string.run_config_plan), checked = on))
        }
        fastOn?.let { on ->
            add(RunConfigRow.Switch(ROW_FAST, stringResource(R.string.run_config_fast), checked = on))
        }
        capability?.extraBooleanSwitches.orEmpty().forEach { option ->
            extraBooleans[option.id]?.let { on ->
                add(RunConfigRow.Switch("$ROW_OPTION_PREFIX${option.id}", labels.title(capability, option), checked = on))
            }
        }
    }
    RunConfigSheet(
        rows = rows,
        title = title,
        recents = recents,
        onRecent = onRecent,
        onFooter = { rowId -> if (rowId == ROW_AGENT) onAction(ComposerRunConfigAction.RefreshAgent) },
        onSelect = { rowId, value ->
            when {
                rowId == ROW_ROLE -> onAction(ComposerRunConfigAction.PickRole(value.takeIf { it != ROW_ROLE_NONE }))
                rowId == ROW_AGENT -> onAction(ComposerRunConfigAction.PickAgent(value))
                rowId == ROW_MODEL -> onAction(ComposerRunConfigAction.PickModel(value))
                rowId == ROW_EFFORT -> onAction(ComposerRunConfigAction.PickEffort(value))
                rowId == ROW_MODE -> onAction(ComposerRunConfigAction.PickMode(value))
                rowId.startsWith(ROW_OPTION_PREFIX) -> onAction(
                    ComposerRunConfigAction.PickOption(rowId.removePrefix(ROW_OPTION_PREFIX), value),
                )
            }
        },
        onToggle = { rowId, on ->
            when {
                rowId == ROW_PLAN -> onAction(ComposerRunConfigAction.TogglePlan(on))
                rowId == ROW_FAST -> onAction(ComposerRunConfigAction.ToggleFast(on))
                rowId.startsWith(ROW_OPTION_PREFIX) -> onAction(
                    ComposerRunConfigAction.ToggleOption(rowId.removePrefix(ROW_OPTION_PREFIX), on),
                )
            }
        },
    )
}

/** Web's run-config sheet as iOS draws it: label + value rows whose options expand in place. */
@Composable
internal fun RunConfigSheet(
    rows: List<RunConfigRow>,
    emptyLabel: String = "—",
    title: String = stringResource(R.string.create_run_config),
    recents: List<PickerOption> = emptyList(),
    onRecent: (String) -> Unit = {},
    onFooter: (String) -> Unit = {},
    onSelect: (String, String) -> Unit,
    onToggle: (String, Boolean) -> Unit = { _, _ -> },
) {
    val colors = LodyTheme.colors
    var open by remember { mutableStateOf<String?>(null) }
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = LodyLayout.screenPaddingX)
            .padding(bottom = LodySpacing.lg),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        Text(
            title,
            style = LodyTheme.typography.headline,
            color = colors.textPrimary,
            modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = LodySpacing.sm),
        )
        if (recents.isNotEmpty()) {
            Text(
                stringResource(R.string.create_run_config_recent),
                style = LodyTheme.typography.footnote,
                color = colors.textTertiary,
                modifier = Modifier.padding(horizontal = LodySpacing.xs),
            )
            OptionList(recents, null, "", onRecent, null, expandsToContent = true)
            HorizontalDivider(color = colors.borderSubtle, modifier = Modifier.padding(vertical = LodySpacing.xs))
        }
        rows.forEach { row ->
            when (row) {
                is RunConfigRow.Switch -> {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = LodySize.controlLg)
                            .clip(RoundedCornerShape(LodyRadius.md))
                            .clickable(role = Role.Switch) { onToggle(row.id, !row.checked) }
                            .padding(horizontal = LodySpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(row.label, style = LodyTheme.typography.subhead, color = colors.textSecondary, modifier = Modifier.weight(1f))
                        Switch(checked = row.checked, onCheckedChange = { onToggle(row.id, it) })
                    }
                }
                is RunConfigRow.Select -> {
                    val current = row.options.firstOrNull { it.selected }
                    val resolvedTitle = current?.title ?: row.valueLabel
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = LodySize.controlLg)
                            .clip(RoundedCornerShape(LodyRadius.md))
                            .clickable(enabled = !row.locked && row.options.isNotEmpty(), role = Role.Button) {
                                open = if (open == row.id) null else row.id
                            }
                            .padding(horizontal = LodySpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                    ) {
                        Text(row.label, style = LodyTheme.typography.subhead, color = colors.textSecondary, modifier = Modifier.widthIn(min = RunConfigLabelWidth))
                        if (current != null) OptionMark(current, LodyIconSize.sm)
                        Text(
                            resolvedTitle ?: emptyLabel,
                            style = LodyTheme.typography.body,
                            color = if (resolvedTitle == null) colors.textTertiary else colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        // A refresh keeps running with the list closed; the row still shows it.
                        if (row.footer?.running == true && open != row.id) RefreshSpinner()
                        if (!row.locked && row.options.isNotEmpty()) PopupIndicator()
                    }
                    AnimatedVisibility(
                        open == row.id && row.options.isNotEmpty(),
                        enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
                        exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
                    ) {
                        Column {
                            OptionList(row.options, null, "", { id -> open = null; onSelect(row.id, id) }, null, expandsToContent = true)
                            row.footer?.let { footer ->
                                HorizontalDivider(color = colors.borderSubtle, modifier = Modifier.padding(vertical = LodySpacing.xxs))
                                FooterAction(footer) { onFooter(row.id) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Laid out and inked like an option (mark, title, footnote), so it reads as the list's last row; the divider and glyph mark it as an action. */
@Composable
private fun FooterAction(footer: RunConfigFooter, onClick: () -> Unit) {
    val colors = LodyTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.controlLg)
            .clip(RoundedCornerShape(LodyRadius.md))
            .clickable(enabled = !footer.running, role = Role.Button, onClick = onClick)
            .padding(horizontal = LodySpacing.xs, vertical = LodySpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Box(Modifier.size(LodyIconSize.md), contentAlignment = Alignment.Center) {
            if (footer.running) RefreshSpinner()
            else Icon(LodyIcons.Refresh, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.md))
        }
        Column(Modifier.weight(1f)) {
            Text(
                footer.title,
                style = LodyTheme.typography.body,
                color = colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            footer.status?.let { status ->
                Text(
                    status,
                    style = LodyTheme.typography.footnote,
                    color = if (footer.statusIsError) colors.dangerDefault else colors.textTertiary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

@Composable
private fun RefreshSpinner() {
    CircularProgressIndicator(Modifier.size(LodyIconSize.sm), color = LodyTheme.colors.iconSecondary, strokeWidth = 1.5.dp)
}

private val RunConfigLabelWidth = LodySize.controlLg * 2
private const val ROW_ROLE = "role"
private const val ROW_ROLE_NONE = "__none__"
private const val ROW_AGENT = "agent"
private const val ROW_MODEL = "model"
private const val ROW_EFFORT = "effort"
private const val ROW_MODE = "mode"
private const val ROW_PLAN = "plan"
private const val ROW_FAST = "fast"
private const val ROW_OPTION_PREFIX = "opt:"
