package app.lody.android.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp

/*
 * Glass form kit: pushed Settings pages and form sheets built from the floating glass material.
 *
 * Invariants (not expressible in types, keep them when editing):
 * - Every host here (page header, form sheet) provides `LocalLodyGlassPage` as its own opaque page
 *   colour and clears `LocalLodyBackdrop`, so glass never samples a backdrop that belongs to another
 *   window or to content scrolling underneath an opaque bar. Callers never add fills to glass.
 * - Glass is for chrome and actions only. Text input and grouped rows sit on solid `bgRaised` cards
 *   over the `bgGrouped` page (iOS inset grouped form), so typing stays legible over any backdrop.
 * - A confirmed action closes its sheet on the tap and runs in `ConfirmedActions`. Only a step whose
 *   result cannot be shown again (recovery, a one-time secret) passes `dismissEnabled = false`: the
 *   close button, scrim tap, Back and swipe-down then refuse to hide it until it settles.
 */

/** Tone of a [LodyGlassCapsuleButton] label; glass itself is never tinted. */
enum class LodyGlassButtonRole { Primary, Destructive }

/**
 * Text action on a glass capsule (iOS glass `.prominent`-less button): frosted like the header
 * controls, label in primary ink or danger ink. Shows [loading] beside the label and ignores taps
 * while loading or disabled.
 */
@Composable
fun LodyGlassCapsuleButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    role: LodyGlassButtonRole = LodyGlassButtonRole.Primary,
    emphasized: Boolean = false,
) {
    val colors = LodyTheme.colors
    val active = enabled && !loading
    val interaction = remember { MutableInteractionSource() }
    val press = rememberLodyGlassPress(interaction, active)
    val tint = when {
        !enabled -> colors.textDisabled
        role == LodyGlassButtonRole.Destructive -> colors.dangerDefault
        emphasized -> colors.accentDefault
        else -> colors.textPrimary
    }
    Box(
        modifier
            .heightIn(min = LodySize.controlLg)
            .lodyGlassPress(press, growth = LodyGlassPressGrowth / 2)
            .lodyFloatingCapsule(fillAlpha = LodyOpacity.glassControlFill, pressAmount = { press.press })
            .clickable(interactionSource = interaction, indication = null, enabled = active, role = Role.Button, onClick = onClick)
            .padding(horizontal = LodySpacing.xl, vertical = LodySpacing.sm),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
            if (loading) LodyLoadingIndicator(Modifier.size(LodyIconSize.md), color = tint)
            Text(
                text,
                style = if (emphasized) LodyTheme.typography.headline.copy(fontWeight = FontWeight.Bold) else LodyTheme.typography.headline,
                color = tint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Header of a pushed page: round glass Back, the title, and trailing glass controls, on an opaque
 * [pageColor] bar (the Home top bar's arrangement).
 */
@Composable
fun LodyGlassPageHeader(
    title: String,
    backLabel: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    navigationIcon: ImageVector = LodyIcons.Back,
    pageColor: Color = LodyTheme.colors.bgGrouped,
    backEnabled: Boolean = true,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides pageColor) {
        Row(
            modifier
                .fillMaxWidth()
                .background(pageColor)
                .statusBarsPadding()
                .padding(horizontal = LodySpacing.sm, vertical = LodySpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
        ) {
            LodyRoundGlassButton(navigationIcon, backLabel, onBack, fillAlpha = LodyOpacity.glassControlFill, enabled = backEnabled)
            Text(
                title,
                Modifier.weight(1f),
                style = LodyTheme.typography.headline,
                color = LodyTheme.colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            trailing()
        }
    }
}

/**
 * Bottom form sheet on the grouped page colour: round glass close (leading by default, or
 * trailing when [closeAtEnd] mirrors an iOS sheet whose navigation bar puts close on the right),
 * centred [title], optional [trailing] glass control on the opposite side, then [content] in a
 * scrolling column with screen padding.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LodyGlassFormSheet(
    title: String,
    closeLabel: String,
    onDismiss: () -> Unit,
    dismissEnabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
    closeAtEnd: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val page = LodyTheme.colors.bgGrouped
    val canDismiss by rememberUpdatedState(dismissEnabled)
    val sheet = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { it != SheetValue.Hidden || canDismiss },
    )
    ModalBottomSheet(
        onDismissRequest = { if (canDismiss) onDismiss() },
        sheetState = sheet,
        containerColor = page,
    ) {
        CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides page) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = LodySpacing.xxl)) {
                Box(Modifier.fillMaxWidth().padding(horizontal = LodySpacing.sm)) {
                    LodyRoundGlassButton(
                        LodyIcons.Close,
                        closeLabel,
                        onClick = { if (canDismiss) onDismiss() },
                        modifier = Modifier.align(if (closeAtEnd) Alignment.CenterEnd else Alignment.CenterStart),
                        fillAlpha = LodyOpacity.glassControlFill,
                        enabled = dismissEnabled,
                    )
                    Text(
                        title,
                        Modifier.align(Alignment.Center).padding(horizontal = LodySize.controlLg + LodySpacing.sm),
                        style = LodyTheme.typography.headline,
                        color = LodyTheme.colors.textPrimary,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (trailing != null) {
                        Box(Modifier.align(if (closeAtEnd) Alignment.CenterStart else Alignment.CenterEnd)) { trailing() }
                    }
                }
                Spacer(Modifier.height(LodySpacing.md))
                Column(
                    Modifier.padding(horizontal = LodyLayout.screenPaddingX),
                    verticalArrangement = Arrangement.spacedBy(LodyLayout.stackGap),
                    content = content,
                )
            }
        }
    }
}

/** An inset grouped section: optional header, a solid `bgRaised` card, optional footer. */
@Composable
fun LodyFormSection(
    modifier: Modifier = Modifier,
    header: String? = null,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = LodyTheme.colors
    Column(modifier.fillMaxWidth()) {
        if (header != null) {
            Text(
                header,
                style = LodyTheme.typography.footnote,
                color = colors.textSecondary,
                modifier = Modifier.padding(start = LodySpacing.lg, bottom = LodySpacing.xs),
            )
        }
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(LodyRadius.lg)).background(colors.bgRaised),
            content = content,
        )
        if (footer != null) {
            Text(
                footer,
                style = LodyTheme.typography.footnote,
                color = colors.textSecondary,
                modifier = Modifier.padding(start = LodySpacing.lg, end = LodySpacing.lg, top = LodySpacing.xs),
            )
        }
    }
}

/** Single-line text field row inside a [LodyFormSection] card. */
@Composable
fun LodyFormTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    autoFocus: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val focus = remember { FocusRequester() }
    if (autoFocus && enabled) LaunchedEffect(Unit) { focus.requestFocus() }
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        enabled = enabled,
        singleLine = true,
        textStyle = type.body.copy(color = if (enabled) colors.textPrimary else colors.textSecondary),
        cursorBrush = SolidColor(colors.accentDefault),
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        visualTransformation = visualTransformation,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.controlLg)
            .focusRequester(focus)
            .semantics { contentDescription = placeholder },
        decorationBox = { inner ->
            Box(Modifier.padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md), contentAlignment = Alignment.CenterStart) {
                if (value.isEmpty()) Text(placeholder, style = type.body, color = colors.textPlaceholder, maxLines = 1)
                inner()
            }
        },
    )
}

/** Tappable row inside a [LodyFormSection] card, with optional leading icon and push chevron. */
@Composable
fun LodyFormActionRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tint: Color = LodyTheme.colors.textPrimary,
    enabled: Boolean = true,
    chevron: Boolean = false,
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.controlLg)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = if (enabled) tint else LodyTheme.colors.iconDisabled, modifier = Modifier.size(LodyIconSize.md))
        Text(
            title,
            Modifier.weight(1f),
            style = LodyTheme.typography.body,
            color = if (enabled) tint else LodyTheme.colors.textDisabled,
        )
        if (chevron) {
            Icon(
                LodyIcons.Forward,
                contentDescription = null,
                tint = LodyTheme.colors.iconTertiary,
                modifier = Modifier.size(LodyIconSize.sm),
            )
        }
    }
}

/** Hairline between rows of one [LodyFormSection] card. */
@Composable
fun LodyFormDivider() {
    HorizontalDivider(Modifier.padding(start = LodySpacing.lg), thickness = Dp.Hairline, color = LodyTheme.colors.borderSubtle)
}

/** Tone of a [LodyFormNotice]. */
enum class LodyNoticeTone { Warning, Danger }

/** Tinted callout for warnings inside forms (subtle fill with its on-subtle ink). */
@Composable
fun LodyFormNotice(lines: List<String>, tone: LodyNoticeTone, modifier: Modifier = Modifier) {
    val colors = LodyTheme.colors
    val (fill, ink) = when (tone) {
        LodyNoticeTone.Warning -> colors.warningSubtle to colors.warningOnSubtle
        LodyNoticeTone.Danger -> colors.dangerSubtle to colors.dangerOnSubtle
    }
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(LodyRadius.lg)).background(fill).padding(LodySpacing.md),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
            Icon(LodyIcons.Alert, contentDescription = null, tint = ink, modifier = Modifier.size(LodyIconSize.sm))
            Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.xs)) {
                lines.forEach { Text(it, style = LodyTheme.typography.footnote, color = ink) }
            }
        }
    }
}

/** A floating glass notice; its action (Edit, Retry) sits beside the message. */
@Composable
fun LodyGlassNotice(data: androidx.compose.material3.SnackbarData) {
    Row(
        Modifier
            .padding(horizontal = LodyLayout.screenPaddingX)
            .lodyFloatingCapsule(elevation = LodyElevations.md, fillAlpha = LodyOpacity.glassControlFill)
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Text(
            data.visuals.message,
            Modifier.weight(1f, fill = false),
            style = LodyTheme.typography.footnote,
            color = LodyTheme.colors.textPrimary,
            maxLines = 4,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
        data.visuals.actionLabel?.let { label ->
            Text(
                label,
                Modifier.clickable(role = Role.Button) { data.performAction() }.heightIn(min = LodySize.controlSm).padding(vertical = LodySpacing.xs),
                style = LodyTheme.typography.footnote.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                color = LodyTheme.colors.accentDefault,
            )
        }
    }
}
