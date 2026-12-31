package app.lody.android.firstrun

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import app.lody.android.R
import app.lody.android.designsystem.LodyBreakpoint
import app.lody.android.designsystem.LodySpacing

/** Home of a workspace with no computer, after "Later": the same pictures, and a way back to the connect page. */
@Composable
internal fun FirstRunGuide(playing: Boolean, onConnect: () -> Unit, padding: PaddingValues = PaddingValues()) {
    Column(Modifier.fillMaxSize().padding(padding), horizontalAlignment = Alignment.CenterHorizontally) {
        FirstRunCarousel(playing, Modifier.weight(1f))
        FirstRunPrimaryButton(
            stringResource(R.string.first_run_guide_connect), onConnect,
            Modifier.widthIn(max = LodyBreakpoint.medium).padding(start = LodySpacing.xxl, top = LodySpacing.md, end = LodySpacing.xxl, bottom = LodySpacing.lg),
        )
    }
}
