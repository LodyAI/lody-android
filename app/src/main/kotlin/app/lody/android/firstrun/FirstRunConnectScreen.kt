package app.lody.android.firstrun

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import app.lody.android.R
import app.lody.android.auth.LastLoginMethod
import app.lody.android.designsystem.LocalLodyBackdrop
import app.lody.android.designsystem.LocalLodyGlassPage
import app.lody.android.designsystem.LodyGlassCapsuleButton
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.designsystem.LodyWorkingGrid

/**
 * Waits for the first computer of a workspace that has none: what Lody does, the download link to
 * send to that computer, and how to sign in there. It asks for no pairing, because a computer
 * signed in to the same account registers itself.
 */
@Composable
internal fun FirstRunConnectScreen(email: String, connectedMachine: String?, playing: Boolean, onLater: () -> Unit) {
    val colors = LodyTheme.colors
    val context = LocalContext.current
    val resources = LocalResources.current
    val haptics = LocalHapticFeedback.current
    val lastLogin = remember { LastLoginMethod.read(context) }
    val url = stringResource(R.string.home_onboarding_download_url)
    var showsSignIn by rememberSaveable { mutableStateOf(false) }
    // The system does not say whether a share was completed, so any return shows the next step.
    val share = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { showsSignIn = true }
    LaunchedEffect(connectedMachine) {
        if (connectedMachine != null) haptics.performHapticFeedback(HapticFeedbackType.Confirm)
    }
    val status = when {
        connectedMachine != null -> stringResource(R.string.first_run_connect_connected, connectedMachine)
        showsSignIn -> signInHint(resources, email, lastLogin)
        else -> stringResource(R.string.home_pairing_waiting)
    }
    CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides colors.bgBase) {
        Column(
            Modifier.fillMaxSize().background(colors.bgBase).windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(top = LodySpacing.xs, bottom = LodySpacing.lg),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = LodySize.controlLg).padding(start = LodySpacing.xxl, end = LodySpacing.lg),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
            ) {
                if (connectedMachine == null) LodyWorkingGrid(size = LodyIconSize.sm, color = colors.textSecondary)
                else Icon(LodyIcons.StateDone, null, Modifier.size(LodyIconSize.sm), tint = colors.stateDone)
                val swap = firstRunSwap()
                AnimatedContent(
                    status, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                    transitionSpec = { swap }, contentAlignment = Alignment.CenterStart, label = "connect-status",
                ) { line ->
                    Text(
                        line, style = LodyTheme.typography.bodySmall,
                        color = if (connectedMachine == null) colors.textSecondary else colors.textPrimary,
                    )
                }
                if (connectedMachine == null) LodyGlassCapsuleButton(stringResource(R.string.status_later), onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                    onLater()
                })
            }
            FirstRunCarousel(playing && connectedMachine == null, Modifier.weight(1f))
            FirstRunCopyLink(onFinished = { showsSignIn = true }, Modifier.padding(top = LodySpacing.xs))
            Spacer(Modifier.height(LodySpacing.lg))
            FirstRunPrimaryButton(
                stringResource(R.string.first_run_connect_share),
                onClick = {
                    // New Session is about to open.
                    if (connectedMachine != null) return@FirstRunPrimaryButton
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
                    share.launch(Intent.createChooser(send, null))
                },
                modifier = Modifier.padding(horizontal = LodySpacing.xxl),
            )
        }
    }
}
