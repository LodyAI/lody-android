package app.lody.android.firstrun

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import app.lody.android.R
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import kotlinx.coroutines.delay

/** The download address. A tap copies it and swaps the line to "Copied" and back, then [onFinished]. */
@Composable
internal fun FirstRunCopyLink(onFinished: () -> Unit, modifier: Modifier = Modifier) {
    val colors = LodyTheme.colors
    val haptics = LocalHapticFeedback.current
    val clipboard = LocalContext.current.getSystemService(ClipboardManager::class.java)
    val url = stringResource(R.string.home_onboarding_download_url)
    val label = stringResource(R.string.home_onboarding_copy_download)
    var copied by remember { mutableStateOf(false) }
    var copies by remember { mutableIntStateOf(0) }
    val finished by rememberUpdatedState(onFinished)
    LaunchedEffect(copies) {
        if (copies == 0) return@LaunchedEffect
        delay(1_500)
        copied = false
        finished()
    }
    Box(
        modifier.clip(CircleShape)
            .clickable(role = Role.Button, onClickLabel = label) {
                clipboard?.setPrimaryClip(ClipData.newPlainText(label, url))
                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                copied = true
                copies++
            }
            .heightIn(min = LodySize.touchTarget).padding(horizontal = LodySpacing.lg)
            .semantics { liveRegion = LiveRegionMode.Polite },
        contentAlignment = Alignment.Center,
    ) {
        val swap = firstRunSwap()
        AnimatedContent(copied, transitionSpec = { swap }, contentAlignment = Alignment.Center, label = "copy-link") { done ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                if (done) Icon(LodyIcons.Check, null, Modifier.size(LodyIconSize.sm), tint = colors.iconSecondary)
                Text(
                    if (done) stringResource(R.string.home_onboarding_copied) else url.removePrefix("https://"),
                    style = LodyTheme.typography.bodyEmphasis, color = colors.textPrimary, maxLines = 1,
                )
                if (!done) Icon(LodyIcons.Copy, null, Modifier.size(LodyIconSize.sm), tint = colors.iconSecondary)
            }
        }
    }
}
