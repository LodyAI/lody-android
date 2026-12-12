package app.lody.android.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import app.lody.android.R
import app.lody.android.designsystem.*

// MARK: - Level 3: Full-Screen Instructions / Prompt Editor

@Composable
internal fun RolePromptEditorPage(
    draft: RoleEditorDraft,
    editable: Boolean,
    onBack: () -> Unit,
) {
    val colors = LodyTheme.colors
    val clipboard = LocalClipboardManager.current
    val hasText = draft.promptPrefix.isNotBlank()

    ProviderSubpageScaffold(
        title = stringResource(R.string.roles_prompt),
        onBack = onBack,
        actions = {
            if (hasText) {
                LodyRoundGlassButton(
                    icon = LodyIcons.Copy,
                    contentDescription = stringResource(R.string.chat_image_copy),
                    onClick = { clipboard.setText(AnnotatedString(draft.promptPrefix)) },
                    visualSize = LodySize.controlMd,
                    fillAlpha = LodyOpacity.glassControlFill,
                )
            }
            if (editable && hasText) {
                LodyRoundGlassButton(
                    icon = LodyIcons.Trash,
                    contentDescription = stringResource(R.string.settings_agent_clear),
                    onClick = { draft.promptPrefix = "" },
                    visualSize = LodySize.controlMd,
                    fillAlpha = LodyOpacity.glassControlFill,
                )
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.sm),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(LodyRadius.lg))
                    .background(colors.bgRaised)
                    .padding(LodySpacing.lg),
            ) {
                if (draft.promptPrefix.isEmpty()) {
                    Text(
                        stringResource(R.string.roles_prompt_hint),
                        style = LodyTheme.typography.body,
                        color = colors.textPlaceholder,
                    )
                }
                BasicTextField(
                    value = draft.promptPrefix,
                    onValueChange = { if (it.length <= 32000) draft.promptPrefix = it },
                    enabled = editable,
                    textStyle = LodyTheme.typography.body.copy(
                        color = if (editable) colors.textPrimary else colors.textSecondary,
                    ),
                    cursorBrush = SolidColor(colors.accentFg),
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = LodySpacing.xs),
                horizontalArrangement = Arrangement.End,
            ) {
                Text(
                    "${draft.promptPrefix.length} / 32,000",
                    style = LodyTheme.typography.caption.copy(fontFamily = FontFamily.Monospace),
                    color = colors.textTertiary,
                )
            }
        }
    }
}
