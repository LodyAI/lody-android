package app.lody.android.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.flow.first
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.LodyGlassPressGrowth
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyOpacity
import app.lody.android.designsystem.LodyRoundGlassButton
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyFloatingCapsule
import app.lody.android.designsystem.lodyGlassPress
import app.lody.android.designsystem.rememberLodyGlassPress

/**
 * Floating in-conversation full-text search bar below [ChatHeader], mirroring iOS `ChatFindBar`
 * with Lody's Android glass capsules (`lodyFloatingCapsule`, `LodyRoundGlassButton`) and the same
 * fading page header backdrop so transcript lines never collide with match status text.
 */
@Composable
internal fun ChatFindBar(
    controller: ChatFindController,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val windowInfo = LocalWindowInfo.current

    LaunchedEffect(controller.focusSerial) {
        if (controller.focusSerial == 0) return@LaunchedEffect
        if (controller.focusKeyboard) {
            snapshotFlow { windowInfo.isWindowFocused }.first { it }
            withFrameNanos { }
            runCatching { focusRequester.requestFocus() }
            keyboard?.show()
        } else {
            focusManager.clearFocus()
            keyboard?.hide()
        }
    }

    val query = controller.query
    val trimmed = controller.trimmedQuery
    val total = controller.totalMatches
    val current = controller.currentDisplayIndex
    val partial = controller.partial

    val placeholder = stringResource(R.string.chat_find_placeholder)
    val clearLabel = stringResource(R.string.home_search_clear)
    val doneLabel = stringResource(R.string.chat_find_done)
    val closeLabel = stringResource(R.string.chat_find_close)
    val prevLabel = stringResource(R.string.chat_find_previous)
    val nextLabel = stringResource(R.string.chat_find_next)
    val noResults = stringResource(R.string.chat_find_no_results)
    val loadedOnly = stringResource(R.string.chat_find_loaded_only)

    val countText = when {
        trimmed.isEmpty() -> ""
        total == 0 -> noResults
        else -> "$current / $total"
    }

    val fadeHeight = LodySize.headerFade
    val bgBase = colors.bgBase

    Column(
        modifier = modifier
            .fillMaxWidth()
            .drawBehind {
                val fadePx = fadeHeight.toPx()
                drawRect(color = bgBase, topLeft = Offset.Zero, size = size)
                drawRect(
                    brush = Brush.verticalGradient(
                        0f to bgBase,
                        1f to Color.Transparent,
                        startY = size.height,
                        endY = size.height + fadePx,
                    ),
                    topLeft = Offset(0f, size.height),
                    size = Size(size.width, fadePx),
                )
            }
            .padding(horizontal = LodySpacing.lg)
            .padding(top = LodySpacing.xs, bottom = LodySpacing.xs)
            .testTag("chat-find"),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.xs),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(LodySize.controlMd)
                    .lodyFloatingCapsule(fillAlpha = LodyOpacity.glassControlFill)
                    .padding(horizontal = LodySpacing.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
            ) {
                Icon(
                    imageVector = LodyIcons.Search,
                    contentDescription = null,
                    tint = colors.iconSecondary,
                    modifier = Modifier.size(LodyIconSize.sm),
                )
                BasicTextField(
                    value = query,
                    onValueChange = { controller.updateQuery(it) },
                    singleLine = true,
                    textStyle = type.body.copy(color = colors.textPrimary),
                    cursorBrush = SolidColor(colors.accentDefault),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Search,
                    ),
                    keyboardActions = KeyboardActions(
                        onSearch = { controller.move(1) },
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(focusRequester)
                        .testTag("chat-find-field")
                        .semantics { contentDescription = placeholder },
                    decorationBox = { inner ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (query.isEmpty()) {
                                Text(
                                    text = placeholder,
                                    style = type.body,
                                    color = colors.textPlaceholder,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            inner()
                        }
                    },
                )
                if (query.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button) { controller.updateQuery("") }
                            .semantics { contentDescription = clearLabel },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = LodyIcons.Close,
                            contentDescription = null,
                            tint = colors.iconSecondary,
                            modifier = Modifier.size(LodyIconSize.sm),
                        )
                    }
                }
            }
            val doneInteraction = remember { MutableInteractionSource() }
            val donePress = rememberLodyGlassPress(doneInteraction, true)
            Box(
                modifier = Modifier
                    .height(LodySize.controlMd)
                    .lodyGlassPress(donePress, growth = LodyGlassPressGrowth / 2)
                    .lodyFloatingCapsule(fillAlpha = LodyOpacity.glassControlFill, pressAmount = { donePress.press })
                    .clickable(
                        interactionSource = doneInteraction,
                        indication = null,
                        role = Role.Button,
                        onClick = onDismiss,
                    )
                    .padding(horizontal = LodySpacing.lg)
                    .testTag("chat-find-close")
                    .semantics { contentDescription = closeLabel },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = doneLabel,
                    style = type.bodyEmphasis,
                    color = colors.textPrimary,
                    maxLines = 1,
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = LodySize.controlMd),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(LodySpacing.xs),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = countText,
                    style = type.footnote.copy(fontFeatureSettings = "tnum"),
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("chat-find-count"),
                )
                if (partial) {
                    Text(
                        text = loadedOnly,
                        style = type.captionRegular,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("chat-find-scope"),
                    )
                }
            }
            LodyRoundGlassButton(
                icon = LodyIcons.Collapse,
                contentDescription = prevLabel,
                touchSize = LodySize.controlMd,
                visualSize = LodySize.controlSm,
                fillAlpha = LodyOpacity.glassControlFill,
                enabled = total > 0,
                onClick = { controller.move(-1) },
                modifier = Modifier.testTag("chat-find-previous"),
            )
            LodyRoundGlassButton(
                icon = LodyIcons.Expand,
                contentDescription = nextLabel,
                touchSize = LodySize.controlMd,
                visualSize = LodySize.controlSm,
                fillAlpha = LodyOpacity.glassControlFill,
                enabled = total > 0,
                onClick = { controller.move(1) },
                modifier = Modifier.testTag("chat-find-next"),
            )
        }
    }
}
