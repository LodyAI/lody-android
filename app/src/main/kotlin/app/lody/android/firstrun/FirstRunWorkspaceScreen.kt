package app.lody.android.firstrun

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import app.lody.android.R
import app.lody.android.auth.LoginField
import app.lody.android.designsystem.LocalLodyBackdrop
import app.lody.android.designsystem.LocalLodyGlassPage
import app.lody.android.designsystem.LodyBreakpoint
import app.lody.android.designsystem.LodyGlassCapsuleButton
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.home.WorkspaceMembersFailure
import app.lody.android.rememberConfirmedActions

/**
 * The step after sign-in for an account with no workspace: name one, or take the name suggested by
 * the account. Home shows it until the account has a workspace, however that happened, and while
 * [creating] until the new one is selected.
 */
@Composable
internal fun FirstRunWorkspaceScreen(
    email: String, accountName: String, creating: Boolean, onCreate: suspend (String) -> Unit, onSignOut: () -> Unit,
) {
    val colors = LodyTheme.colors
    val resources = LocalResources.current
    val haptics = LocalHapticFeedback.current
    val keyboardFocus = LocalFocusManager.current
    val confirmed = rememberConfirmedActions(remember { SnackbarHostState() })
    val defaultName = stringResource(R.string.first_run_workspace_default_name)
    val failedText = stringResource(R.string.workspace_create_failed)
    val suggestion = remember(email, accountName, resources) {
        WorkspaceNameSuggestion.make(email, accountName, defaultName) { resources.getString(R.string.first_run_workspace_owned_name, it) }
    }
    var name by rememberSaveable { mutableStateOf("") }
    var requested by remember { mutableStateOf(false) }
    val submitting = requested || creating
    var failure by remember { mutableStateOf<WorkspaceMembersFailure?>(null) }
    // Naming is the only thing to do here, so the keyboard is up from the start.
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (name.isEmpty()) runCatching { focus.requestFocus() } }

    fun create() {
        val wanted = name.trim()
        if (submitting || wanted.isEmpty()) return
        keyboardFocus.clearFocus()
        requested = true
        failure = null
        confirmed.run(
            failure = { failedText },
            silent = { true },
            onFailure = {
                requested = false
                failure = it as? WorkspaceMembersFailure ?: WorkspaceMembersFailure("request_failed")
                haptics.performHapticFeedback(HapticFeedbackType.Reject)
            },
            onSuccess = { requested = false },
        ) { onCreate(wanted) }
    }

    CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides colors.bgBase) {
        Box(Modifier.fillMaxSize().background(colors.bgBase).windowInsetsPadding(WindowInsets.safeDrawing), Alignment.TopCenter) {
            Column(Modifier.widthIn(max = LodyBreakpoint.medium).fillMaxSize().padding(top = LodySpacing.xs, bottom = LodySpacing.lg)) {
                // The page cannot be dismissed, so a wrong account needs a way back.
                LodyGlassCapsuleButton(
                    stringResource(R.string.home_sign_out),
                    onClick = { haptics.performHapticFeedback(HapticFeedbackType.ContextClick); onSignOut() },
                    modifier = Modifier.align(Alignment.End).padding(end = LodySpacing.lg),
                )
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                        .padding(horizontal = LodySpacing.xxl, vertical = LodySpacing.xxl),
                ) {
                    Text(
                        stringResource(R.string.first_run_workspace_title), Modifier.semantics { heading() },
                        style = LodyTheme.typography.largeTitle, color = colors.textPrimary,
                    )
                    Spacer(Modifier.height(LodySpacing.sm))
                    Text(stringResource(R.string.first_run_workspace_body), style = LodyTheme.typography.body, color = colors.textSecondary)
                    Spacer(Modifier.height(LodySpacing.xxxl))
                    LoginField(
                        stringResource(R.string.workspace_create_name_placeholder), name,
                        onValue = { name = it.take(120); failure = null },
                        placeholder = defaultName, enabled = !submitting,
                        keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Words, imeAction = ImeAction.Done),
                        actions = KeyboardActions(onDone = { create() }),
                        focus = focus,
                    )
                    failure?.let {
                        Text(
                            stringResource(if (it.isFreeLimitReached) R.string.workspace_create_free_limit_generic else R.string.workspace_create_failed),
                            Modifier.padding(top = LodySpacing.md).semantics { liveRegion = LiveRegionMode.Polite },
                            style = LodyTheme.typography.footnote, color = colors.dangerDefault,
                        )
                    }
                    if (name.isEmpty()) Box(
                        Modifier.padding(top = LodySpacing.md).heightIn(min = LodySize.touchTarget).clip(CircleShape)
                            .background(colors.fillTertiary)
                            .clickable(role = Role.Button) {
                                haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                                name = suggestion
                                create()
                            }
                            .padding(horizontal = LodySpacing.lg),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            stringResource(R.string.first_run_workspace_use, suggestion),
                            style = LodyTheme.typography.subhead, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                FirstRunPrimaryButton(
                    stringResource(R.string.workspace_create_submit), ::create,
                    Modifier.padding(horizontal = LodySpacing.xxl), enabled = name.isNotBlank(), loading = submitting,
                )
            }
        }
    }
}
