// First-run guide on the Chats tab; web counterpart: `MobileHomeOnboarding` in `mobile/mobile-home-screen.tsx`.
//
// Opens from an empty catalog and keeps an active pairing visible through registration.

package app.lody.android.home

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.PersistableBundle
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import app.lody.android.R
import app.lody.android.cloud.MachinePairingState
import app.lody.android.cloud.ONBOARDING_INSTALL_COMMAND
import app.lody.android.designsystem.LodyButton
import app.lody.android.designsystem.LodyIconButton
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyRadius
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTextButton
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow

internal val LocalMachinePairing = staticCompositionLocalOf<((RuntimeScope) -> Flow<MachinePairingState>)?> { null }

@Stable
internal class HomeOnboardingPairing {
    var state by mutableStateOf<MachinePairingState>(MachinePairingState.Loading)
        private set
    var keepGuide by mutableStateOf(false)
        private set
    var running by mutableStateOf(true)
        private set
    var attempt by mutableIntStateOf(0)
        private set

    suspend fun observe(observedAttempt: Int, states: Flow<MachinePairingState>) {
        states.collect { next ->
            if (running && observedAttempt == attempt) {
                if (next is MachinePairingState.Waiting || next == MachinePairingState.Connected) keepGuide = true
                state = next
            }
        }
    }

    fun generate() {
        state = MachinePairingState.Loading
        attempt++
        running = true
    }

    fun dismiss() {
        running = false
        keepGuide = false
        state = MachinePairingState.Fallback
    }
}

private enum class Copied { Command, Link }

// Compatibility key for ClipDescription.EXTRA_IS_SENSITIVE, introduced in API 33.
private const val SENSITIVE_CLIPBOARD_EXTRA = "android.content.extra.IS_SENSITIVE"

@Composable
internal fun HomeOnboarding(padding: PaddingValues, pairing: HomeOnboardingPairing?) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val context = LocalContext.current
    val clipboard = context.getSystemService(ClipboardManager::class.java)
    val downloadUrl = stringResource(R.string.home_onboarding_download_url)
    var copied by remember(pairing?.attempt) { mutableStateOf<Copied?>(null) }
    LaunchedEffect(copied) { if (copied != null) { delay(2000); copied = null } }
    fun copy(label: String, text: String, kind: Copied, sensitive: Boolean = false) {
        val clip = ClipData.newPlainText(label, text)
        if (sensitive) {
            clip.description.extras = PersistableBundle().apply { putBoolean(SENSITIVE_CLIPBOARD_EXTRA, true) }
        }
        clipboard?.setPrimaryClip(clip)
        copied = kind
    }
    fun share(text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        context.startActivity(Intent.createChooser(send, null))
    }

    Box(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = LodyLayout.readableMaxWidth).fillMaxWidth()
                .padding(horizontal = LodyLayout.screenPaddingX, vertical = LodySpacing.xxl),
            verticalArrangement = Arrangement.spacedBy(LodySpacing.lg),
        ) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(LodySpacing.md)) {
                Box(
                    Modifier.size(LodySize.controlLg).clip(RoundedCornerShape(LodyRadius.xl)).background(colors.fillSecondary),
                    contentAlignment = Alignment.Center,
                ) { Icon(LodyIcons.Machine, null, Modifier.size(LodyIconSize.lg), tint = colors.iconSecondary) }
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(LodySpacing.xs)) {
                    Text(
                        stringResource(R.string.home_onboarding_title), style = type.headline, color = colors.textPrimary,
                        textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() },
                    )
                    Text(stringResource(R.string.home_onboarding_description), style = type.subhead, color = colors.textSecondary, textAlign = TextAlign.Center)
                }
            }

            InstallerCard(
                pairing = pairing,
                copied = copied == Copied.Command,
                onCopy = { label, command, sensitive -> copy(label, command, Copied.Command, sensitive) },
                onShare = ::share,
            )

            // Path 2: the desktop app, handed to the computer as a link.
            OnboardingCard(LodyIcons.Desktop, stringResource(R.string.home_onboarding_desktop_heading), stringResource(R.string.home_onboarding_desktop_hint)) {
                Row(
                    Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    LodyButton(
                        onClick = { share(downloadUrl) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(LodyRadius.lg),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.bgInverse, contentColor = colors.textInverse),
                    ) {
                        Icon(LodyIcons.Share, null, Modifier.size(LodyIconSize.sm))
                        Text(stringResource(R.string.home_onboarding_share_download), Modifier.padding(start = LodySpacing.sm), style = type.bodyEmphasis)
                    }
                    val copyLabel = stringResource(R.string.home_onboarding_copy_download)
                    val copiedLabel = stringResource(R.string.home_onboarding_copied)
                    val isCopied = copied == Copied.Link
                    LodyIconButton(
                        onClick = { copy(copyLabel, downloadUrl, Copied.Link) },
                        modifier = Modifier.semantics { contentDescription = if (isCopied) copiedLabel else "$copyLabel: $downloadUrl" },
                    ) { CopyGlyph(isCopied) }
                }
            }

            // What happens next, so the user knows the flow continues on this phone.
            Column(Modifier.padding(horizontal = LodySpacing.xs), verticalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                Text(
                    stringResource(R.string.home_onboarding_next_heading), style = type.caption, color = colors.textTertiary,
                    modifier = Modifier.semantics { heading() },
                )
                listOf(R.string.home_onboarding_next_machine, R.string.home_onboarding_next_agent, R.string.home_onboarding_next_chat)
                    .forEachIndexed { index, step ->
                        Row(horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                            Box(
                                Modifier.size(LodySize.badge).clip(CircleShape).background(colors.fillSecondary),
                                contentAlignment = Alignment.Center,
                            ) { Text("${index + 1}", style = type.micro, color = colors.textSecondary) }
                            Text(stringResource(step), Modifier.weight(1f), style = type.footnote, color = colors.textSecondary)
                        }
                    }
            }
        }
    }
}

@Composable
private fun OnboardingCard(icon: ImageVector, title: String, hint: String, content: @Composable () -> Unit) {
    val colors = LodyTheme.colors
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(LodyRadius.xl)).background(colors.bgRaised).padding(LodySpacing.lg),
        verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
            Icon(icon, null, Modifier.size(LodyIconSize.sm), tint = colors.iconSecondary)
            Text(title, style = LodyTheme.typography.bodyEmphasis, color = colors.textPrimary, modifier = Modifier.semantics { heading() })
        }
        content()
        Text(hint, style = LodyTheme.typography.footnote, color = colors.textSecondary)
    }
}

@Composable
private fun InstallerCard(
    pairing: HomeOnboardingPairing?,
    copied: Boolean,
    onCopy: (String, String, Boolean) -> Unit,
    onShare: (String) -> Unit,
) {
    val colors = LodyTheme.colors
    val state = pairing?.state ?: MachinePairingState.Fallback
    val waiting = state as? MachinePairingState.Waiting
    var now by remember(waiting) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(waiting) {
        if (waiting != null) {
            while (now < waiting.expiresAt) {
                delay(minOf(1_000, waiting.expiresAt - now))
                now = System.currentTimeMillis()
            }
        }
    }
    val remainingSeconds = waiting?.let { ((it.expiresAt - now).coerceAtLeast(0) + 999) / 1_000 } ?: 0
    val display = if (waiting != null && remainingSeconds == 0L) MachinePairingState.Expired else state
    val command = when (display) {
        is MachinePairingState.Waiting -> display.command
        MachinePairingState.Fallback -> ONBOARDING_INSTALL_COMMAND
        else -> null
    }
    val status = when (display) {
        MachinePairingState.Loading -> R.string.home_pairing_loading
        is MachinePairingState.Waiting -> R.string.home_pairing_waiting
        MachinePairingState.Claimed -> R.string.home_pairing_signing_in
        MachinePairingState.Connected -> R.string.home_pairing_connected
        MachinePairingState.Expired -> R.string.home_pairing_expired
        MachinePairingState.Fallback -> R.string.home_pairing_fallback
    }
    val canGenerate = pairing != null && (display == MachinePairingState.Expired ||
        display == MachinePairingState.Connected || display == MachinePairingState.Fallback)
    val canDismiss = pairing != null && (pairing.keepGuide || display == MachinePairingState.Loading)

    OnboardingCard(
        LodyIcons.Terminal,
        stringResource(R.string.home_onboarding_command_heading),
        stringResource(R.string.home_onboarding_command_hint),
    ) {
        if (command != null) {
            val copyLabel = stringResource(R.string.home_onboarding_copy_command)
            val shareLabel = stringResource(R.string.home_onboarding_share_command)
            val copiedLabel = stringResource(R.string.home_onboarding_copied)
            fun stillUsable() = waiting == null || waiting.expiresAt > System.currentTimeMillis()
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                Row(
                    Modifier.weight(1f).heightIn(min = LodySize.controlLg)
                        .clip(RoundedCornerShape(LodyRadius.lg)).background(colors.bgSunken)
                        .clickable(role = Role.Button, onClickLabel = copyLabel) {
                            if (stillUsable()) onCopy(copyLabel, command, waiting != null)
                        }
                        .semantics { contentDescription = if (copied) copiedLabel else copyLabel }
                        .padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                ) {
                    Text(command, Modifier.weight(1f), style = LodyTheme.typography.codeSmall, color = colors.textPrimary)
                    CopyGlyph(copied)
                }
                LodyIconButton(
                    onClick = { if (stillUsable()) onShare(command) },
                    modifier = Modifier.semantics { contentDescription = shareLabel },
                ) {
                    Icon(LodyIcons.Share, null, Modifier.size(LodyIconSize.sm), tint = colors.iconSecondary)
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.xs)) {
            Text(
                stringResource(status), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = LodyTheme.typography.footnote,
                color = if (display == MachinePairingState.Connected) colors.successDefault else colors.textSecondary,
            )
            if (display is MachinePairingState.Waiting) {
                Text(
                    stringResource(R.string.home_pairing_countdown, remainingSeconds / 60, remainingSeconds % 60),
                    style = LodyTheme.typography.caption, color = colors.textTertiary,
                )
            }
        }
        if (pairing != null && (canGenerate || canDismiss)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(LodySpacing.sm)) {
                if (canGenerate) {
                    LodyButton(onClick = pairing::generate) { Text(stringResource(R.string.home_pairing_generate)) }
                }
                if (canDismiss) {
                    val label = if (canGenerate) R.string.home_pairing_done else R.string.home_pairing_cancel
                    LodyTextButton(onClick = pairing::dismiss) { Text(stringResource(label)) }
                }
            }
        }
    }
}

/** Copy, or a check for a moment after copying. */
@Composable
private fun CopyGlyph(copied: Boolean) {
    val colors = LodyTheme.colors
    Icon(
        if (copied) LodyIcons.Check else LodyIcons.Copy, null, Modifier.size(LodyIconSize.sm),
        tint = if (copied) colors.successDefault else colors.iconSecondary,
    )
}
