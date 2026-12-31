package app.lody.android.auth

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.VisualTransformation
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyStroke
import app.lody.android.designsystem.LodyTheme

/** A small label above an outlined field, shared by sign-in and the first-run workspace page. */
@Composable
internal fun LoginField(
    label: String, value: String, onValue: (String) -> Unit, placeholder: String, enabled: Boolean,
    keyboard: KeyboardOptions, actions: KeyboardActions, modifier: Modifier = Modifier, focus: FocusRequester? = null,
    transformation: VisualTransformation = VisualTransformation.None, trailing: (@Composable () -> Unit)? = null,
) {
    val colors = LodyTheme.colors
    var focused by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
        BasicText(label, style = LodyTheme.typography.bodySmall.copy(color = colors.textSecondary))
        BasicTextField(
            value, onValue,
            Modifier.fillMaxWidth().then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
                .onFocusChanged { focused = it.isFocused }.semantics { contentDescription = label },
            enabled = enabled, singleLine = true, textStyle = LodyTheme.typography.body.copy(color = colors.textPrimary),
            keyboardOptions = keyboard, keyboardActions = actions, visualTransformation = transformation,
            cursorBrush = SolidColor(colors.textPrimary),
            decorationBox = { inner ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = LodySize.controlLg)
                        .border(LodyStroke.default, if (focused) colors.textPrimary else colors.borderDefault, RoundedCornerShape(LodyRadius.lg))
                        .padding(start = LodySpacing.lg, end = if (trailing == null) LodySpacing.lg else LodySpacing.none),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) {
                        if (value.isEmpty()) BasicText(placeholder, style = LodyTheme.typography.body.copy(color = colors.textPlaceholder), maxLines = 1)
                        inner()
                    }
                    trailing?.invoke()
                }
            },
        )
    }
}
