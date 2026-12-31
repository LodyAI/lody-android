package app.lody.android.firstrun

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.lody.android.R
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.LodyWorkingGrid

/** Stands in for Home right after sign-in, until the first sync says whether Chats or the connect page follows. */
@Composable
internal fun FirstRunSyncScreen() {
    val colors = LodyTheme.colors
    val loading = stringResource(R.string.home_loading)
    Box(
        // On regular widths it lies over Home, which must not take touches meanwhile.
        Modifier.fillMaxSize().background(colors.bgBase).pointerInput(Unit) {}.semantics { contentDescription = loading },
        contentAlignment = Alignment.Center,
    ) { LodyWorkingGrid(size = LodyIconSize.md, color = colors.textSecondary) }
}
