package app.lody.android.home

import app.lody.android.designsystem.LodyDropdownMenu as DropdownMenu
import app.lody.android.designsystem.LodyDropdownMenuItem as DropdownMenuItem
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.*
import app.lody.android.runtime.ProviderChoice

internal enum class ProviderBadgeTone { Neutral, Accent, Warning, Success, Destructive }

@Composable
internal fun ProviderPill(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tone: ProviderBadgeTone = ProviderBadgeTone.Neutral,
) {
    val colors = LodyTheme.colors
    val fg = when (tone) {
        ProviderBadgeTone.Neutral -> colors.textSecondary
        ProviderBadgeTone.Accent -> colors.accentFg
        ProviderBadgeTone.Warning -> colors.warningDefault
        ProviderBadgeTone.Success -> colors.successDefault
        ProviderBadgeTone.Destructive -> colors.dangerDefault
    }
    val bg = when (tone) {
        ProviderBadgeTone.Neutral -> colors.fillTertiary
        ProviderBadgeTone.Accent -> colors.accentSubtle
        ProviderBadgeTone.Warning -> colors.warningSubtle
        ProviderBadgeTone.Success -> colors.successSubtle
        ProviderBadgeTone.Destructive -> colors.dangerSubtle
    }
    Row(
        modifier
            .clip(RoundedCornerShape(LodyRadius.full))
            .background(bg)
            .padding(horizontal = LodySpacing.sm, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(12.dp), tint = fg)
        }
        if (text.isNotEmpty()) {
            Text(text, style = LodyTheme.typography.caption, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Rounded surface card container grouping related provider settings with consistent horizontal margins. */
@Composable
internal fun ProviderCardGroup(
    header: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LodyTheme.colors
    Column(modifier.fillMaxWidth().padding(horizontal = LodyLayout.screenPaddingX)) {
        if (!header.isNullOrBlank()) {
            Text(
                header,
                style = LodyTheme.typography.footnote.copy(fontWeight = FontWeight.SemiBold),
                color = colors.textSecondary,
                modifier = Modifier.padding(start = LodySpacing.xs, bottom = LodySpacing.xs),
            )
        }
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(LodyRadius.lg))
                .background(colors.bgRaised),
            content = content,
        )
    }
}

@Composable
internal fun ProviderCardDivider(
    startInset: Dp = LodySpacing.lg + LodyIconSize.md + LodySpacing.md,
) {
    HorizontalDivider(
        Modifier.padding(start = startInset),
        thickness = Dp.Hairline,
        color = LodyTheme.colors.borderSubtle,
    )
}

/**
 * Icon-led navigation or action row inside a [ProviderCardGroup]. Shows a leading icon, short title,
 * optional trailing value or pill badge, and a clear disclosure chevron.
 */
@Composable
internal fun ProviderNavRow(
    title: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    value: String? = null,
    placeholder: Boolean = false,
    badge: String? = null,
    badgeIcon: ImageVector? = null,
    badgeTone: ProviderBadgeTone = ProviderBadgeTone.Neutral,
    destructive: Boolean = false,
    iconTint: Color? = null,
    showChevron: Boolean = true,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val colors = LodyTheme.colors
    val labelInk = when {
        destructive && enabled -> colors.dangerDefault
        destructive -> colors.dangerDefault.copy(alpha = 0.4f)
        enabled -> colors.textPrimary
        else -> colors.textDisabled
    }
    val leadingInk = when {
        destructive -> labelInk
        iconTint != null && enabled -> iconTint
        enabled -> colors.iconSecondary
        else -> colors.iconDisabled
    }
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.listRow)
            .then(if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Icon(icon, null, Modifier.size(LodyIconSize.md), tint = leadingInk)
        Text(title, Modifier.weight(1f), style = LodyTheme.typography.body, color = labelInk, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (!value.isNullOrBlank()) {
            Text(
                value,
                style = LodyTheme.typography.subhead,
                color = if (!enabled) colors.textDisabled else if (placeholder) colors.textTertiary else colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 160.dp),
            )
        }
        if (!badge.isNullOrBlank() || badgeIcon != null) {
            ProviderPill(badge.orEmpty(), icon = badgeIcon, tone = badgeTone)
        }
        if (showChevron && onClick != null) {
            Icon(LodyIcons.Forward, null, Modifier.size(LodyIconSize.sm), tint = if (enabled) colors.iconTertiary else colors.iconDisabled)
        }
    }
}

/**
 * Unmistakable inline text input inside a [ProviderCardGroup]: icon + label header (with optional
 * status pill such as a write-only "Set" badge) above a rounded input box with clear & eye controls.
 */
@Composable
internal fun ProviderInlineInputRow(
    label: String,
    icon: ImageVector,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    enabled: Boolean = true,
    monospace: Boolean = false,
    secret: Boolean = false,
    isUrl: Boolean = false,
    badge: String? = null,
    badgeIcon: ImageVector? = null,
    badgeTone: ProviderBadgeTone = ProviderBadgeTone.Neutral,
) {
    val colors = LodyTheme.colors
    var focused by remember { mutableStateOf(false) }
    var revealed by remember { mutableStateOf(false) }
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
        ) {
            Icon(icon, null, Modifier.size(14.dp), tint = colors.iconSecondary)
            Text(
                label,
                Modifier.weight(1f),
                style = LodyTheme.typography.footnote.copy(fontWeight = FontWeight.Medium),
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!badge.isNullOrBlank() || badgeIcon != null) {
                ProviderPill(badge.orEmpty(), icon = badgeIcon, tone = badgeTone)
            }
        }
        val boxShape = RoundedCornerShape(LodyRadius.md)
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 42.dp)
                .clip(boxShape)
                .background(if (enabled) colors.fillTertiary else colors.fillDisabled)
                .border(
                    width = 1.dp,
                    color = if (focused && enabled) colors.borderFocus else Color.Transparent,
                    shape = boxShape,
                )
                .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
        ) {
            val baseStyle = LodyTheme.typography.body.copy(
                color = if (enabled) colors.textPrimary else colors.textSecondary,
                fontFamily = if (monospace) FontFamily.Monospace else LodyTheme.typography.body.fontFamily,
            )
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty() && placeholder.isNotEmpty()) {
                    Text(
                        placeholder,
                        style = baseStyle.copy(color = colors.textPlaceholder),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    enabled = enabled,
                    singleLine = true,
                    textStyle = baseStyle,
                    cursorBrush = SolidColor(colors.accentFg),
                    visualTransformation = if (secret && !revealed) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = when {
                            secret -> KeyboardType.Password
                            isUrl -> KeyboardType.Uri
                            else -> KeyboardType.Text
                        },
                        autoCorrectEnabled = false,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { focused = it.isFocused },
                )
            }
            if (value.isNotEmpty() && enabled) {
                Icon(
                    LodyIcons.Close,
                    stringResource(R.string.settings_agent_clear),
                    Modifier
                        .size(LodyIconSize.sm)
                        .clickable(role = Role.Button) { onValueChange("") },
                    tint = colors.iconTertiary,
                )
            }
            if (secret && enabled) {
                Icon(
                    if (revealed) LodyIcons.EyeOff else LodyIcons.Eye,
                    stringResource(R.string.settings_agent_toggle_visibility),
                    Modifier
                        .size(LodyIconSize.sm)
                        .clickable(role = Role.Button) { revealed = !revealed },
                    tint = colors.iconSecondary,
                )
            }
        }
    }
}

/** Inline 1-tap segmented switch for 2-3 mutually exclusive choices (Official/Custom, ChatGPT/API Key). */
@Composable
internal fun ProviderSegmentedRow(
    label: String,
    icon: ImageVector,
    options: List<Pair<String, String>>,
    selectedId: String,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    val colors = LodyTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs)) {
            Icon(icon, null, Modifier.size(14.dp), tint = colors.iconSecondary)
            Text(
                label,
                style = LodyTheme.typography.footnote.copy(fontWeight = FontWeight.Medium),
                color = colors.textSecondary,
                maxLines = 1,
            )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min)
                .clip(RoundedCornerShape(LodyRadius.md))
                .background(colors.fillTertiary)
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            options.forEach { (id, title) ->
                val selected = id == selectedId
                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 34.dp)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(LodyRadius.sm))
                        .background(if (selected) colors.bgRaised else Color.Transparent)
                        .clickable(enabled = enabled && !selected, role = Role.RadioButton) { onSelect(id) }
                        .padding(horizontal = LodySpacing.sm, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        title,
                        style = LodyTheme.typography.footnote.copy(fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
                        color = if (!enabled) colors.textDisabled else if (selected) colors.textPrimary else colors.textSecondary,
                        // Three choices ("Machine default", "ChatGPT", "Custom API") do not fit one line on narrow phones.
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** Inline dropdown choice row anchored to the card row (for cluster endpoints, title pickers, etc.). */
@Composable
internal fun ProviderChoiceRow(
    label: String,
    icon: ImageVector,
    value: String,
    choices: List<ProviderChoice>,
    enabled: Boolean,
    placeholder: String? = null,
    onChange: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val selectedName = choices.find { it.id == value }?.name
    Box {
        ProviderNavRow(
            title = label,
            icon = icon,
            value = selectedName ?: placeholder,
            placeholder = selectedName == null,
            enabled = enabled && choices.isNotEmpty(),
            onClick = { open = true },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.align(Alignment.TopEnd)) {
            choices.forEach { item ->
                DropdownMenuItem(
                    text = { Text(item.name) },
                    onClick = { open = false; onChange(item.id) },
                    trailingIcon = {
                        if (item.id == value) {
                            Icon(LodyIcons.Check, stringResource(R.string.settings_agent_selected), Modifier.size(LodyIconSize.sm), tint = LodyTheme.colors.accentFg)
                        }
                    },
                )
            }
        }
    }
}

@Composable
internal fun ProviderSwitchRow(
    label: String,
    icon: ImageVector? = null,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
) {
    val colors = LodyTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.listRow)
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(LodyIconSize.md), tint = if (enabled) colors.iconSecondary else colors.iconDisabled)
        }
        Text(label, Modifier.weight(1f), style = LodyTheme.typography.body, color = if (enabled) colors.textPrimary else colors.textDisabled)
        LodySettingsSwitch(checked = checked, enabled = enabled, onCheckedChange = onChange)
    }
}

/** Shared LodyGlass scaffold for pushed Agent subpages with floating glass header chrome. */
@Composable
internal fun ProviderSubpageScaffold(
    title: String,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    val pageColor = LodyTheme.colors.bgBase
    val backdrop = rememberLodyBackdrop(pageColor)
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val contentPadding = PaddingValues(
        top = statusTop + LodySize.controlLg + LodySpacing.sm * 2,
        bottom = navBottom,
    )
    CompositionLocalProvider(LocalLodyBackdrop provides backdrop, LocalLodyGlassPage provides pageColor) {
        Box(Modifier.fillMaxSize().background(pageColor)) {
            Box(Modifier.fillMaxSize().lodyBackdropSource(backdrop)) {
                content(contentPadding)
            }
            Row(
                Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            0f to pageColor,
                            0.75f to pageColor.copy(alpha = 0.88f),
                            1f to Color.Transparent,
                        )
                    )
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                    .padding(horizontal = LodySpacing.sm, vertical = LodySpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
            ) {
                LodyRoundGlassButton(
                    icon = LodyIcons.Back,
                    contentDescription = stringResource(R.string.settings_agent_back),
                    onClick = onBack,
                    visualSize = LodySize.controlMd,
                    fillAlpha = LodyOpacity.glassControlFill,
                )
                Text(
                    title,
                    Modifier.weight(1f).padding(start = LodySpacing.xs),
                    style = LodyTheme.typography.headline,
                    color = LodyTheme.colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                actions()
            }
        }
    }
}
