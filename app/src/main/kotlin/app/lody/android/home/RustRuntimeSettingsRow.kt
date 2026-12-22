package app.lody.android.home

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import app.lody.android.R
import app.lody.android.designsystem.*

/**
 * Developer-mode switch for the Rust runtime. Where the native library cannot load (a device that is
 * not arm64-v8a), the switch is shown off and disabled with a note, since turning it on does nothing.
 */
@Composable
internal fun RustRuntimeSettingsRow(
    nativeAvailable: Boolean,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    SettingsLine(stringResource(R.string.settings_rust_runtime), LodyIcons.Lock,
        subtitle = stringResource(
            if (nativeAvailable) R.string.settings_rust_runtime_hint else R.string.settings_rust_runtime_unavailable,
        ), trailing = {
            LodySettingsSwitch(
                checked = nativeAvailable && checked,
                onCheckedChange = onCheckedChange,
                enabled = nativeAvailable,
            )
        })
}
