package app.lody.android.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lody.android.R
import app.lody.android.designsystem.LodyFormDivider
import app.lody.android.designsystem.LodyFormSection
import app.lody.android.designsystem.LodyGlassFormSheet
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyOpacity
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyStroke
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyFloatingCapsule
import app.lody.android.designsystem.lodyGlassPress
import app.lody.android.designsystem.rememberLodyGlassPress

/**
 * Lightweight active filter chip strip rendered directly under [HomeHeader] whenever Machine or
 * Owner filters are active. Chips remove individually on `×` or open their focused picker on tap;
 * a pinned trailing Clear pill stays reachable regardless of horizontal scroll.
 */
@Composable
internal fun HomeActiveFilterBar(
    machines: List<HomeMachineCandidate>,
    owners: List<HomeOwnerCandidate>,
    pageColor: Color,
    insetsSides: WindowInsetsSides = WindowInsetsSides.Horizontal,
    onTapMachines: () -> Unit,
    onTapOwners: () -> Unit,
    onRemoveMachine: (String) -> Unit,
    onRemoveOwner: (String) -> Unit,
    onClearAll: () -> Unit,
) {
    val colors = LodyTheme.colors
    val clearLabel = stringResource(R.string.home_filter_clear)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(pageColor)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(insetsSides))
            .padding(
                start = LodyLayout.screenPaddingX,
                end = LodyLayout.screenPaddingX,
                top = LodySpacing.xxs,
                bottom = LodySpacing.xs,
            )
            .testTag("home-active-filter-bar"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(end = LodySpacing.md),
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs + LodySpacing.xxs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                machines.forEach { machine ->
                    HomeFilterChip(
                        label = machine.name,
                        removeDescription = stringResource(R.string.home_filter_remove, machine.name),
                        leading = {
                            when (machine.online) {
                                true -> Box(Modifier.size(6.dp).background(colors.successDefault, CircleShape))
                                false -> Box(Modifier.size(6.dp).background(colors.iconTertiary, CircleShape))
                                null -> Icon(
                                    machineFilterIcon(machine.os),
                                    contentDescription = null,
                                    tint = colors.accentOnSubtle,
                                    modifier = Modifier.size(LodyIconSize.xs),
                                )
                            }
                        },
                        onClick = onTapMachines,
                        onRemove = { onRemoveMachine(machine.id) },
                        modifier = Modifier.testTag("home-filter-chip-machine:${machine.id}"),
                    )
                }
                owners.forEach { owner ->
                    HomeFilterChip(
                        label = owner.shortName,
                        removeDescription = stringResource(R.string.home_filter_remove, owner.displayName),
                        leading = { FilterChipAvatar(owner.imageUrl, owner.displayName, size = 16.dp) },
                        onClick = onTapOwners,
                        onRemove = { onRemoveOwner(owner.id) },
                        modifier = Modifier.testTag("home-filter-chip-owner:${owner.id}"),
                    )
                }
            }
            Box(
                Modifier
                    .align(Alignment.CenterEnd)
                    .width(20.dp)
                    .height(LodySize.chip)
                    .background(Brush.horizontalGradient(listOf(Color.Transparent, pageColor))),
            )
        }
        Spacer(Modifier.width(LodySpacing.xs))
        Box(
            modifier = Modifier
                .height(LodySize.chip)
                .clip(CircleShape)
                .background(colors.fillSecondary)
                .clickable(role = Role.Button, onClick = onClearAll)
                .padding(horizontal = LodySpacing.sm + LodySpacing.xxs)
                .testTag("home-filter-clear-all"),
            contentAlignment = Alignment.Center,
        ) {
            Text(clearLabel, style = LodyTheme.typography.caption, color = colors.textSecondary, maxLines = 1)
        }
    }
}

@Composable
private fun HomeFilterChip(
    label: String,
    removeDescription: String,
    leading: @Composable () -> Unit,
    onClick: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    Row(
        modifier = modifier
            .height(LodySize.chip)
            .clip(CircleShape)
            .background(colors.accentSubtle)
            .border(0.75.dp, colors.accentDefault.copy(alpha = 0.28f), CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = LodySpacing.sm, end = LodySpacing.xs + LodySpacing.xxs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs + LodySpacing.xxs),
    ) {
        leading()
        Text(
            label,
            style = LodyTheme.typography.caption,
            color = colors.accentOnSubtle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Box(
            modifier = Modifier
                .size(18.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onRemove)
                .semantics { contentDescription = removeDescription },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                LodyIcons.Close,
                contentDescription = null,
                tint = colors.accentOnSubtle.copy(alpha = 0.72f),
                modifier = Modifier.size(LodyIconSize.xs),
            )
        }
    }
}

/**
 * Filter section embedded inside [ViewMenu]: summary drill-in rows for Machines (when `> 1`
 * candidate machine) and Owners (when `> 1` workspace member), plus an inline Clear action when
 * either filter is active.
 */
@Composable
internal fun HomeFilterMenuSection(
    showMachines: Boolean,
    showOwners: Boolean,
    machineSummary: String,
    machinesActive: Boolean,
    ownerSummary: String,
    ownersActive: Boolean,
    onOpenMachines: () -> Unit,
    onOpenOwners: () -> Unit,
    onClearFilters: () -> Unit,
) {
    val colors = LodyTheme.colors
    val hasActive = machinesActive || ownersActive
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = LodySpacing.lg,
                end = LodySpacing.md,
                top = LodySpacing.sm + LodySpacing.xxs,
                bottom = LodySpacing.xs,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            stringResource(R.string.home_filter_heading),
            style = LodyTheme.typography.footnote,
            color = colors.textTertiary,
            modifier = Modifier.semantics { heading() },
        )
        if (hasActive) {
            Text(
                stringResource(R.string.home_filter_clear),
                style = LodyTheme.typography.caption,
                color = colors.accentFg,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onClearFilters)
                    .padding(horizontal = LodySpacing.xs, vertical = LodySpacing.xxs)
                    .testTag("home-view-menu-clear-filters"),
            )
        }
    }
    if (showMachines) {
        FilterMenuTriggerRow(
            icon = LodyIcons.Machine,
            label = stringResource(R.string.home_filter_machines),
            summary = machineSummary,
            active = machinesActive,
            onClick = onOpenMachines,
            modifier = Modifier.testTag("home-view-menu-machines"),
        )
    }
    if (showOwners) {
        FilterMenuTriggerRow(
            icon = LodyIcons.Users,
            label = stringResource(R.string.home_filter_owners),
            summary = ownerSummary,
            active = ownersActive,
            onClick = onOpenOwners,
            modifier = Modifier.testTag("home-view-menu-owners"),
        )
    }
}

@Composable
private fun FilterMenuTriggerRow(
    icon: ImageVector,
    label: String,
    summary: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.touchTarget)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = LodySpacing.lg, end = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (active) colors.accentFg else colors.iconPrimary,
            modifier = Modifier.size(LodyIconSize.md),
        )
        Spacer(Modifier.width(LodySpacing.md))
        Text(
            label,
            style = LodyTheme.typography.body,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(LodySpacing.sm))
        Text(
            summary,
            style = LodyTheme.typography.footnote,
            color = if (active) colors.accentFg else colors.textTertiary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(LodySpacing.xs))
        Icon(
            LodyIcons.Forward,
            contentDescription = null,
            tint = colors.iconTertiary,
            modifier = Modifier.size(14.dp),
        )
    }
}

/**
 * Focused searchable Glass sheet for multi-select Machine filtering.
 *
 * Lists online machines first (with green status indicator) and offline machines that still have
 * visible chats below; offline machines with 0 chats are omitted.
 */
@Composable
internal fun HomeMachineFilterSheet(
    candidates: List<HomeMachineCandidate>,
    selected: Set<String>,
    onToggle: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LodyTheme.colors
    var query by remember { mutableStateOf("") }
    val filtered = remember(candidates, query) {
        val q = query.trim()
        if (q.isEmpty()) candidates
        else candidates.filter { it.name.contains(q, ignoreCase = true) || it.id.contains(q, ignoreCase = true) }
    }
    val hasKnownPresence = remember(candidates) { candidates.any { it.online != null } }
    val online = remember(filtered, hasKnownPresence) { if (hasKnownPresence) filtered.filter { it.online == true } else emptyList() }
    val offline = remember(filtered, hasKnownPresence) { if (hasKnownPresence) filtered.filter { it.online != true } else emptyList() }

    LodyGlassFormSheet(
        title = stringResource(R.string.home_filter_machines),
        closeLabel = stringResource(R.string.home_filter_close),
        onDismiss = onDismiss,
        trailing = if (selected.isNotEmpty()) {
            { FilterSheetActionPill(stringResource(R.string.home_filter_clear), onClick = onClear) }
        } else null,
    ) {
        LodyFormSection {
            FilterSheetSearchField(
                value = query,
                onValueChange = { query = it },
                placeholder = stringResource(R.string.home_filter_search_machines),
            )
        }

        if (filtered.isEmpty()) {
            Text(
                stringResource(R.string.home_filter_no_machines),
                style = LodyTheme.typography.bodySmall,
                color = colors.textSecondary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = LodySpacing.xl),
            )
        } else if (hasKnownPresence) {
            if (online.isNotEmpty()) {
                LodyFormSection(header = stringResource(R.string.settings_agent_online)) {
                    online.forEachIndexed { index, machine ->
                        MachineCandidateRow(machine, selected = machine.id in selected) { onToggle(machine.id) }
                        if (index < online.lastIndex) LodyFormDivider()
                    }
                }
            }
            if (offline.isNotEmpty()) {
                LodyFormSection(
                    header = stringResource(R.string.settings_agent_offline),
                    footer = stringResource(R.string.home_filter_offline_footer),
                ) {
                    offline.forEachIndexed { index, machine ->
                        MachineCandidateRow(machine, selected = machine.id in selected) { onToggle(machine.id) }
                        if (index < offline.lastIndex) LodyFormDivider()
                    }
                }
            }
        } else {
            LodyFormSection {
                filtered.forEachIndexed { index, machine ->
                    MachineCandidateRow(machine, selected = machine.id in selected) { onToggle(machine.id) }
                    if (index < filtered.lastIndex) LodyFormDivider()
                }
            }
        }
    }
}

/**
 * Focused searchable Glass sheet for multi-select Owner filtering alongside `My tasks` / `Team tasks`.
 */
@Composable
internal fun HomeOwnerFilterSheet(
    scope: HomeScope,
    onSelectScope: (HomeScope) -> Unit,
    candidates: List<HomeOwnerCandidate>,
    selected: Set<String>,
    onToggle: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LodyTheme.colors
    var query by remember { mutableStateOf("") }
    val filtered = remember(candidates, query) {
        val q = query.trim()
        if (q.isEmpty()) candidates
        else candidates.filter { it.displayName.contains(q, ignoreCase = true) }
    }

    LodyGlassFormSheet(
        title = stringResource(R.string.home_filter_owners),
        closeLabel = stringResource(R.string.home_filter_close),
        onDismiss = onDismiss,
        trailing = if (selected.isNotEmpty()) {
            { FilterSheetActionPill(stringResource(R.string.home_filter_clear), onClick = onClear) }
        } else null,
    ) {
        LodyFormSection(header = stringResource(R.string.home_view_scope)) {
            OwnerScopeSegmentedControl(
                scope = if (selected.isNotEmpty()) HomeScope.Team else scope,
                onSelectScope = onSelectScope,
            )
        }

        LodyFormSection(header = stringResource(R.string.home_filter_by_member)) {
            FilterSheetSearchField(
                value = query,
                onValueChange = { query = it },
                placeholder = stringResource(R.string.home_filter_search_owners),
            )
            LodyFormDivider()
            if (filtered.isEmpty()) {
                Text(
                    stringResource(R.string.home_filter_no_owners),
                    style = LodyTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = LodySpacing.xl),
                )
            } else {
                filtered.forEachIndexed { index, owner ->
                    val chosen = owner.id in selected
                    val label = if (owner.isMe) {
                        stringResource(R.string.home_filter_you_suffix, owner.displayName)
                    } else owner.displayName
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = LodySize.controlLg)
                            .toggleable(value = chosen, role = Role.Checkbox) { onToggle(owner.id) }
                            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm)
                            .testTag("home-owner-option:${owner.id}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                    ) {
                        Avatar(owner.imageUrl, owner.displayName, LodySize.avatarMd)
                        Text(
                            label,
                            style = LodyTheme.typography.body.copy(fontWeight = if (chosen) FontWeight.Medium else FontWeight.Normal),
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (owner.sessionCount > 0) {
                            Text(
                                owner.sessionCount.toString(),
                                style = LodyTheme.typography.footnote.copy(fontFeatureSettings = "tnum"),
                                color = colors.textTertiary,
                            )
                        }
                        Icon(
                            LodyIcons.Check,
                            contentDescription = null,
                            tint = if (chosen) colors.accentFg else Color.Transparent,
                            modifier = Modifier.size(LodyIconSize.sm),
                        )
                    }
                    if (index < filtered.lastIndex) LodyFormDivider()
                }
            }
        }
    }
}

@Composable
private fun MachineCandidateRow(
    machine: HomeMachineCandidate,
    selected: Boolean,
    onToggle: () -> Unit,
) {
    val colors = LodyTheme.colors
    val muted = machine.online == false
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.controlLg)
            .toggleable(value = selected, role = Role.Checkbox) { onToggle() }
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.sm)
            .testTag("home-machine-option:${machine.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Box(Modifier.size(LodyIconSize.md)) {
            Icon(
                machineFilterIcon(machine.os),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                tint = if (muted) colors.iconTertiary else colors.iconPrimary,
            )
            if (machine.online != null) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .offset(LodySpacing.xxs, LodySpacing.xxs)
                        .size(LodySize.dot + LodyStroke.strong * 2)
                        .background(colors.bgRaised, CircleShape)
                        .padding(LodyStroke.strong)
                        .background(if (machine.online) colors.successDefault else colors.iconTertiary, CircleShape),
                )
            }
        }
        Text(
            machine.name,
            style = LodyTheme.typography.body.copy(fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal),
            color = if (muted) colors.textSecondary else colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (machine.sessionCount > 0) {
            Text(
                machine.sessionCount.toString(),
                style = LodyTheme.typography.footnote.copy(fontFeatureSettings = "tnum"),
                color = colors.textTertiary,
            )
        }
        Icon(
            LodyIcons.Check,
            contentDescription = null,
            tint = if (selected) colors.accentFg else Color.Transparent,
            modifier = Modifier.size(LodyIconSize.sm),
        )
    }
}

@Composable
private fun FilterSheetSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val clearLabel = stringResource(R.string.home_search_clear)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 42.dp)
            .padding(horizontal = LodySpacing.md, vertical = LodySpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        Icon(LodyIcons.Search, contentDescription = null, tint = colors.iconTertiary, modifier = Modifier.size(LodyIconSize.sm))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = type.bodySmall.copy(color = colors.textPrimary),
            cursorBrush = SolidColor(colors.accentDefault),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            modifier = Modifier.weight(1f).semantics { contentDescription = placeholder },
            decorationBox = { inner ->
                if (value.isEmpty()) Text(placeholder, style = type.bodySmall, color = colors.textPlaceholder, maxLines = 1)
                inner()
            },
        )
        if (value.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .size(LodySize.controlXs)
                    .clip(CircleShape)
                    .clickable(role = Role.Button) { onValueChange("") }
                    .semantics { contentDescription = clearLabel },
                contentAlignment = Alignment.Center,
            ) {
                Icon(LodyIcons.Close, contentDescription = null, tint = colors.iconSecondary, modifier = Modifier.size(LodyIconSize.sm))
            }
        }
    }
}

@Composable
private fun FilterSheetActionPill(label: String, onClick: () -> Unit) {
    val colors = LodyTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val press = rememberLodyGlassPress(interaction)
    Box(
        modifier = Modifier
            .heightIn(min = LodySize.controlMd)
            .lodyGlassPress(press)
            .lodyFloatingCapsule(fillAlpha = LodyOpacity.glassControlFill, pressAmount = { press.press })
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = LodySpacing.md, vertical = LodySpacing.xs),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = LodyTheme.typography.subhead, color = colors.accentFg, maxLines = 1)
    }
}

@Composable
private fun OwnerScopeSegmentedControl(
    scope: HomeScope,
    onSelectScope: (HomeScope) -> Unit,
) {
    val colors = LodyTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(LodySpacing.sm + LodySpacing.xxs)
            .clip(RoundedCornerShape(LodyRadius.md))
            .background(colors.bgSunken)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        HomeScope.entries.forEach { option ->
            val chosen = option == scope
            val label = stringResource(if (option == HomeScope.Mine) R.string.home_scope_mine else R.string.home_scope_team)
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clip(RoundedCornerShape(LodyRadius.sm))
                    .background(if (chosen) colors.fillSecondary else Color.Transparent)
                    .then(
                        if (chosen) Modifier.border(0.5.dp, colors.borderSubtle, RoundedCornerShape(LodyRadius.sm))
                        else Modifier,
                    )
                    .clickable(role = Role.RadioButton) { onSelectScope(option) },
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    if (option == HomeScope.Mine) LodyIcons.User else LodyIcons.Users,
                    contentDescription = null,
                    tint = if (chosen) colors.textPrimary else colors.textSecondary,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    label,
                    style = LodyTheme.typography.label.copy(fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Medium),
                    color = if (chosen) colors.textPrimary else colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun FilterChipAvatar(url: String?, name: String, size: Dp) {
    if (!url.isNullOrBlank()) {
        Avatar(url, name, size)
    } else {
        val colors = LodyTheme.colors
        val fontSize = 9.5.sp
        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(colors.fillSecondary),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                name.take(1).uppercase(),
                style = LodyTheme.typography.micro.copy(fontSize = fontSize, lineHeight = fontSize, fontWeight = FontWeight.SemiBold),
                color = colors.textPrimary,
            )
        }
    }
}

private fun machineFilterIcon(os: String?): ImageVector = when (os?.lowercase()) {
    "darwin", "macos", "mac" -> LodyIcons.Machine
    "win32", "windows" -> LodyIcons.Desktop
    "linux" -> LodyIcons.Server
    else -> LodyIcons.Machine
}
