package app.lody.android.chat

import app.lody.android.designsystem.LodyDropdownMenu as DropdownMenu
import app.lody.android.designsystem.LodyDropdownMenuItem as DropdownMenuItem
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme

/**
 * Shared composer `+` menu used by both new chat and conversation screens.
 *
 * Mirrors Web `AttachmentAddMenu` and iOS `ChatAttachmentMenuView` / `ChatMcpSelectionView`:
 * root actions (Photos, Files, and an MCP trigger row when workspace MCP servers exist) push
 * onto an in-place multi-select MCP server panel that stays open while toggling servers and
 * resets to the root level whenever reopened.
 */
@Composable
internal fun ComposerAddMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    onPickPhotos: () -> Unit,
    onPickFiles: () -> Unit,
    mcp: ComposerMcpState? = null,
    onToggleMcpServer: ((String) -> Unit)? = null,
) {
    var showingMcp by remember { mutableStateOf(false) }
    LaunchedEffect(expanded) {
        if (!expanded) showingMcp = false
    }
    LaunchedEffect(mcp?.hasServers) {
        if (mcp?.hasServers != true && showingMcp) showingMcp = false
    }
    val colors = LodyTheme.colors
    val typography = LodyTheme.typography
    val haptic = LocalHapticFeedback.current

    // A focusable popup takes the editor window away from the IME. Keep the editor focused while
    // any keyboard (docked, floating, or animating in) is active; ordinary menus keep focusable.
    val density = LocalDensity.current
    @OptIn(ExperimentalLayoutApi::class)
    val isImeVisible = WindowInsets.isImeVisible
    val imeInsets = WindowInsets.ime
    @OptIn(ExperimentalLayoutApi::class)
    val imeTargetInsets = WindowInsets.imeAnimationTarget
    val imeInsetVisible by remember(imeInsets, density) {
        derivedStateOf { imeInsets.getBottom(density) > 0 }
    }
    val imeTargetVisible by remember(imeTargetInsets, density) {
        derivedStateOf { imeTargetInsets.getBottom(density) > 0 }
    }
    val imeActive = isComposerImeActive(
        imeVisible = isImeVisible,
        imeInsetVisible = imeInsetVisible,
        imeTargetVisible = imeTargetVisible,
    )

    DropdownMenu(
        expanded = expanded,
        focusable = !imeActive,
        onDismissRequest = {
            showingMcp = false
            onDismiss()
        },
    ) {
        AnimatedContent(
            targetState = showingMcp && mcp?.hasServers == true,
            transitionSpec = {
                if (targetState) {
                    (slideInHorizontally { it / 3 } + fadeIn()) togetherWith (slideOutHorizontally { -it / 3 } + fadeOut())
                } else {
                    (slideInHorizontally { -it / 3 } + fadeIn()) togetherWith (slideOutHorizontally { it / 3 } + fadeOut())
                }
            },
            label = "composer-add-menu",
        ) { inMcpPanel ->
            if (!inMcpPanel) {
                Column(Modifier.width(236.dp)) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_attach_photos), style = typography.body, color = colors.textPrimary) },
                        leadingIcon = { Icon(LodyIcons.Image, contentDescription = null, tint = colors.iconPrimary, modifier = Modifier.size(LodyIconSize.sm)) },
                        onClick = {
                            onDismiss()
                            onPickPhotos()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.chat_attach_files), style = typography.body, color = colors.textPrimary) },
                        leadingIcon = { Icon(LodyIcons.File, contentDescription = null, tint = colors.iconPrimary, modifier = Modifier.size(LodyIconSize.sm)) },
                        onClick = {
                            onDismiss()
                            onPickFiles()
                        },
                    )
                    if (mcp != null && mcp.hasServers) {
                        HorizontalDivider(color = colors.borderSubtle, modifier = Modifier.padding(vertical = LodySpacing.xxs))
                        val count = mcp.selectedCount
                        val label = if (count > 0) {
                            pluralStringResource(R.plurals.session_mcp_load_count, count, count)
                        } else {
                            stringResource(R.string.session_mcp_load_none)
                        }
                        DropdownMenuItem(
                            text = {
                                Text(
                                    label,
                                    style = typography.body,
                                    color = if (mcp.disabled) colors.textTertiary else colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    LodyIcons.Plug,
                                    contentDescription = null,
                                    tint = if (mcp.disabled) colors.iconTertiary else colors.iconPrimary,
                                    modifier = Modifier.size(LodyIconSize.sm),
                                )
                            },
                            trailingIcon = {
                                Icon(
                                    LodyIcons.Forward,
                                    contentDescription = null,
                                    tint = colors.iconTertiary,
                                    modifier = Modifier.size(LodyIconSize.xs),
                                )
                            },
                            enabled = !mcp.disabled,
                            onClick = { showingMcp = true },
                        )
                    }
                }
            } else if (mcp != null) {
                val selectedSet = mcp.selectedIds.toSet()
                Column(Modifier.width(300.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = LodySize.controlMd)
                            .clickable(role = Role.Button) { showingMcp = false }
                            .padding(horizontal = LodySpacing.md, vertical = LodySpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    ) {
                        Icon(
                            LodyIcons.Back,
                            contentDescription = stringResource(R.string.chat_back),
                            tint = colors.iconSecondary,
                            modifier = Modifier.size(LodyIconSize.sm),
                        )
                        Text(
                            stringResource(R.string.session_mcp_title),
                            style = typography.subhead,
                            color = colors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    HorizontalDivider(color = colors.borderSubtle)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        mcp.servers.forEach { server ->
                            val isSelected = server.id in selectedSet
                            val detail = SessionMcpSelection.detail(server)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .semantics { selected = isSelected }
                                    .clickable(enabled = !mcp.disabled, role = Role.Checkbox) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        onToggleMcpServer?.invoke(server.id)
                                    }
                                    .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                            ) {
                                Box(Modifier.size(LodyIconSize.sm), contentAlignment = Alignment.Center) {
                                    if (isSelected) {
                                        Icon(
                                            LodyIcons.Check,
                                            contentDescription = null,
                                            tint = colors.accentDefault,
                                            modifier = Modifier.size(LodyIconSize.sm),
                                        )
                                    }
                                }
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        server.name,
                                        style = typography.body,
                                        color = if (mcp.disabled) colors.textTertiary else colors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        detail.text,
                                        style = if (detail.monospaced) {
                                            typography.footnote.copy(fontFamily = FontFamily.Monospace)
                                        } else {
                                            typography.footnote
                                        },
                                        color = colors.textSecondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                    if (mcp.existingSession) {
                        HorizontalDivider(color = colors.borderSubtle)
                        Spacer(Modifier.size(LodySpacing.xxs))
                        Text(
                            stringResource(R.string.session_mcp_next_start_hint),
                            style = typography.footnote,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(horizontal = LodySpacing.md, vertical = LodySpacing.xs),
                        )
                    }
                }
            }
        }
    }
}

/** True when a docked, floating, or opening soft keyboard should keep host window focus. */
internal fun isComposerImeActive(
    imeVisible: Boolean,
    imeInsetVisible: Boolean,
    imeTargetVisible: Boolean,
): Boolean = imeVisible || imeInsetVisible || imeTargetVisible
