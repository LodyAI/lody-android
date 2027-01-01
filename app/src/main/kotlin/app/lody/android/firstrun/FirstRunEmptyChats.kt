package app.lody.android.firstrun

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import app.lody.android.R
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme

/**
 * Chats of a workspace with no computer, after "Later". It leaves the pictures and their
 * headings to the connect page, so opening that page shows something new.
 */
@Composable
internal fun FirstRunEmptyChats(onConnect: () -> Unit, padding: PaddingValues = PaddingValues()) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding).padding(horizontal = LodySpacing.xxl),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        FirstRunEmptyChatsArt()
        Text(
            stringResource(R.string.home_empty),
            Modifier.padding(top = LodySpacing.lg, bottom = LodySpacing.xl).semantics { heading() },
            style = LodyTheme.typography.title, color = LodyTheme.colors.textPrimary, textAlign = TextAlign.Center,
        )
        FirstRunPrimaryButton(stringResource(R.string.first_run_guide_connect), onConnect, Modifier.width(IntrinsicSize.Max))
    }
}
