package app.lody.android.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import app.lody.android.R
import app.lody.android.designsystem.LocalLodyBackdrop
import app.lody.android.designsystem.LocalLodyGlassPage
import app.lody.android.designsystem.LodyGlassCapsuleButton
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyOpacity
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.lodyFloatingSurface

/** A local project's display name: the rule desktop, Web and the CLI store it by. */
internal object ProjectDisplayName {
    const val LIMIT = 100
    private val blank = Regex("""[\s\p{Z}\p{Cc}]+""")

    /** One line without surrounding space, or null when nothing is left of it. */
    fun normalize(value: String): String? = value.replace(blank, " ").trim().ifEmpty { null }

    /** The name a project has until it is given another. A POSIX path may hold a backslash. */
    fun folder(rootPath: String): String? =
        (if (rootPath.startsWith("/")) rootPath.split('/') else rootPath.split('/', '\\')).lastOrNull { it.isNotEmpty() }

    /**
     * What Save stores for the typed text (an emptied field returns to the folder name), or null
     * when there is nothing to save.
     */
    fun change(typed: String, current: String, rootPath: String): String? =
        (normalize(typed) ?: folder(rootPath))?.takeIf { it != current && it.length <= LIMIT }
}

/**
 * Rename editor over the page that asked for it: the name is selected for replacement and the
 * placeholder is the folder name an emptied field returns to.
 */
@Composable
internal fun RenameProjectDialog(
    current: String,
    rootPath: String,
    /** A name that failed to save earlier. */
    typed: String?,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    val colors = LodyTheme.colors
    val clearLabel = stringResource(R.string.project_settings_clear)
    val title = stringResource(R.string.project_settings_rename_title)
    var draft by remember { mutableStateOf((typed ?: current).let { TextFieldValue(it, TextRange(0, it.length)) }) }
    val focus = remember { FocusRequester() }
    val next = ProjectDisplayName.change(draft.text, current, rootPath)

    Dialog(onDismissRequest = onDismiss) {
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
        CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides colors.bgBase) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .lodyFloatingSurface(shape = RoundedCornerShape(LodyRadius.xl), fillAlpha = LodyOpacity.glassControlFill)
                    .padding(LodySpacing.xl),
                verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
            ) {
                Text(title, style = LodyTheme.typography.headline, color = colors.textPrimary)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = LodySize.listRow)
                        .clip(RoundedCornerShape(LodyRadius.md))
                        .background(colors.fillTertiary)
                        .padding(horizontal = LodySpacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    BasicTextField(
                        value = draft,
                        // Text an input method is still composing is left alone until it is committed.
                        onValueChange = { if (it.composition != null || it.text.length <= ProjectDisplayName.LIMIT || it.text.length < draft.text.length) draft = it },
                        singleLine = true,
                        textStyle = LodyTheme.typography.body.copy(color = colors.textPrimary),
                        cursorBrush = SolidColor(colors.accentDefault),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { if (next != null) onSave(next) }),
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(focus)
                            .semantics { contentDescription = title }
                            .testTag("project-rename-input"),
                        decorationBox = { inner ->
                            Box(contentAlignment = Alignment.CenterStart) {
                                if (draft.text.isEmpty()) {
                                    Text(
                                        ProjectDisplayName.folder(rootPath).orEmpty(),
                                        style = LodyTheme.typography.body,
                                        color = colors.textPlaceholder,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                inner()
                            }
                        },
                    )
                    if (draft.text.isNotEmpty()) {
                        Box(
                            Modifier
                                .size(LodySize.controlXs)
                                .clip(CircleShape)
                                .clickable(role = Role.Button) { draft = TextFieldValue("") }
                                .semantics { contentDescription = clearLabel },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(LodyIcons.Close, null, Modifier.size(LodyIconSize.sm), tint = colors.iconSecondary)
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm, Alignment.End),
                ) {
                    LodyGlassCapsuleButton(text = stringResource(R.string.settings_agent_cancel), onClick = onDismiss)
                    LodyGlassCapsuleButton(
                        text = stringResource(R.string.settings_agent_save),
                        enabled = next != null,
                        emphasized = true,
                        onClick = { if (next != null) onSave(next) },
                        modifier = Modifier.testTag("project-rename-save"),
                    )
                }
            }
        }
    }
}
