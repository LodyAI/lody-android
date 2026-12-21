package app.lody.android.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.lody.android.R
import app.lody.android.designsystem.LodyElevations
import app.lody.android.designsystem.LodyFormTextField
import app.lody.android.designsystem.LodyGlassButtonRole
import app.lody.android.designsystem.LodyGlassCapsuleButton
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyMenuIcons
import app.lody.android.designsystem.LodyOpacity
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodyStroke
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.LocalLodyBackdrop
import app.lody.android.designsystem.LocalLodyGlassPage
import app.lody.android.designsystem.lodyFloatingSurface
import app.lody.android.runtime.QuestionMeta

/** The mask iOS `PermissionQuestionView` shows for a entered secret answer. */
internal const val SecretQuestionAnswerMask = "••••••••"

/** One question's draft: chosen labels, or typed text (iOS `PermissionQuestionView.Draft`). */
internal data class QuestionDraft(val labels: List<String> = emptyList(), val text: String = "") {
    val answered: Boolean get() = text.isNotBlank() || labels.isNotEmpty()
}

/** iOS section footer: free text, one choice, or several. */
@Composable
internal fun questionHelperText(question: QuestionMeta.Question): String = stringResource(
    when {
        question.options.isEmpty() -> R.string.chat_question_free_text
        question.multiSelect -> R.string.chat_question_multiple
        else -> R.string.chat_question_single
    },
)

/**
 * The iOS `question-custom` list row: pencil icon, `Your answer` / `Other…` until text is entered,
 * then the answer itself (masked for secret questions), and a trailing checkmark when selected.
 */
@Composable
internal fun QuestionCustomRow(
    title: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.controlLg)
            .selectable(selected = selected, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        Icon(
            LodyMenuIcons.Pencil,
            contentDescription = null,
            tint = if (enabled) colors.textSecondary else colors.iconDisabled,
            modifier = Modifier.size(LodyIconSize.sm),
        )
        Text(
            title,
            Modifier.weight(1f),
            style = type.callout,
            color = if (enabled) colors.textPrimary else colors.textDisabled,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (selected) {
            Icon(
                LodyIcons.Check,
                contentDescription = null,
                tint = colors.accentDefault,
                modifier = Modifier.size(LodyIconSize.sm),
            )
        }
    }
}

/** The row title for a question's custom answer (iOS `PermissionQuestionView.render`). */
@Composable
internal fun questionCustomRowTitle(question: QuestionMeta.Question, text: String): String {
    val placeholder = stringResource(if (question.options.isEmpty()) R.string.chat_question_custom else R.string.chat_question_other)
    return when {
        text.isEmpty() -> placeholder
        question.isSecret -> SecretQuestionAnswerMask
        else -> text
    }
}

/** iOS `LodyListRow` option: clickable title + newline-joined subtitle, trailing checkmark when selected. */
@Composable
internal fun QuestionOptionRow(
    option: QuestionMeta.Option,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val description = option.description?.takeIf { it.isNotBlank() }
    val preview = option.preview?.takeIf { it.isNotBlank() }
    val subtitle = listOfNotNull(description, preview).joinToString("\n")
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = LodySize.controlLg)
            .selectable(selected = selected, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(LodySpacing.xxs)) {
            Text(
                option.label,
                style = type.callout,
                color = if (enabled) colors.textPrimary else colors.textDisabled,
            )
            if (subtitle.isNotEmpty()) {
                Text(
                    subtitle,
                    style = if (preview != null) type.code else type.footnote,
                    color = if (enabled) colors.textSecondary else colors.textDisabled,
                )
            }
        }
        if (selected) {
            Icon(
                LodyIcons.Check,
                contentDescription = null,
                tint = colors.accentDefault,
                modifier = Modifier.size(LodyIconSize.sm),
            )
        }
    }
}

/**
 * The iOS `UIAlertController` alert-style Glass prompt behind the `Other…` / `Your answer` row:
 * a compact centered card with a centered bold header (falling back to the question when the
 * header is blank), centered secondary question text, a full-width filled rounded text field
 * (masked for secret questions), and an equal-width Cancel / Done button row under a hairline.
 * Done is the emphasized primary capsule and trims the entered text; Cancel leaves it unchanged.
 */
@Composable
internal fun QuestionCustomAnswerDialog(
    question: QuestionMeta.Question,
    initialText: String,
    enabled: Boolean = true,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    var text by remember(initialText) { mutableStateOf(initialText) }
    val placeholder = stringResource(if (question.options.isEmpty()) R.string.chat_question_custom else R.string.chat_question_other)
    val title = question.header.ifBlank { question.question }
    val message = question.question.takeIf { it.isNotBlank() && it != title }
    val finish = { if (enabled) onConfirm(text.trim()) }
    Dialog(onDismissRequest = { if (enabled) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides colors.bgBase) {
            Box(
                Modifier.fillMaxSize()
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                        if (enabled) onDismiss()
                    }
                    .padding(horizontal = LodySpacing.xxl),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    Modifier.widthIn(max = 300.dp).fillMaxWidth()
                        .lodyFloatingSurface(
                            shape = RoundedCornerShape(LodyRadius.xl),
                            elevation = LodyElevations.lg,
                            fillAlpha = LodyOpacity.glassControlFill,
                        )
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
                ) {
                    Column(
                        Modifier.fillMaxWidth()
                            .padding(start = LodySpacing.xl, end = LodySpacing.xl, top = LodySpacing.xl, bottom = LodySpacing.lg),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    ) {
                        if (title.isNotBlank()) {
                            Text(
                                title,
                                Modifier.fillMaxWidth(),
                                style = type.headline,
                                color = colors.textPrimary,
                                textAlign = TextAlign.Center,
                            )
                        }
                        if (message != null) {
                            Text(
                                message,
                                Modifier.fillMaxWidth(),
                                style = type.footnote,
                                color = colors.textSecondary,
                                textAlign = TextAlign.Center,
                            )
                        }
                        Column(
                            Modifier.fillMaxWidth()
                                .padding(top = LodySpacing.xs)
                                .clip(RoundedCornerShape(LodyRadius.md))
                                .background(colors.fillTertiary)
                                .border(LodyStroke.default, colors.borderSubtle, RoundedCornerShape(LodyRadius.md)),
                        ) {
                            LodyFormTextField(
                                value = text,
                                onValueChange = { if (enabled) text = it },
                                placeholder = placeholder,
                                enabled = enabled,
                                autoFocus = true,
                                keyboardOptions = if (question.isSecret) {
                                    KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done, autoCorrectEnabled = false)
                                } else {
                                    KeyboardOptions(imeAction = ImeAction.Done)
                                },
                                keyboardActions = KeyboardActions(onDone = { finish() }),
                                visualTransformation = if (question.isSecret) PasswordVisualTransformation() else VisualTransformation.None,
                            )
                        }
                    }
                    HorizontalDivider(Modifier.fillMaxWidth(), thickness = Dp.Hairline, color = colors.borderSubtle)
                    Row(
                        Modifier.fillMaxWidth().padding(LodySpacing.md),
                        horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                    ) {
                        LodyGlassCapsuleButton(
                            text = stringResource(R.string.status_cancel),
                            onClick = onDismiss,
                            modifier = Modifier.weight(1f),
                            enabled = enabled,
                        )
                        LodyGlassCapsuleButton(
                            text = stringResource(R.string.chat_question_done),
                            onClick = finish,
                            modifier = Modifier.weight(1f),
                            enabled = enabled,
                            role = LodyGlassButtonRole.Primary,
                            emphasized = true,
                        )
                    }
                }
            }
        }
    }
}
