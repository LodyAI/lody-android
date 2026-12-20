package app.lody.android.e2ee.join

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.LocalLodyBackdrop
import app.lody.android.designsystem.LocalLodyGlassPage
import app.lody.android.designsystem.LodyFormDivider
import app.lody.android.designsystem.LodyFormNotice
import app.lody.android.designsystem.LodyFormSection
import app.lody.android.designsystem.LodyGlassCapsuleButton
import app.lody.android.designsystem.LodyGlassPageHeader
import app.lody.android.designsystem.LodyIconSize
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyLayout
import app.lody.android.designsystem.LodyLoadingIndicator
import app.lody.android.designsystem.LodyNoticeTone
import app.lody.android.designsystem.LodySize
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.e2ee.E2eeCommandFailure
import app.lody.android.e2ee.E2eePendingInvite
import app.lody.android.e2ee.E2eeSessionStore
import app.lody.android.e2ee.E2eeWorkspaceStateKind
import app.lody.android.e2ee.gate.E2eeRedaction
import app.lody.android.e2ee.settings.E2eeSecureWindowEffect
import app.lody.android.runtime.rust.UniFfiMobileClientFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface E2eeInviteJoinStep {
    data class Preview(
        val invite: E2eePendingInvite,
        val workspaceLabel: String?,
        val inviterHint: String?,
    ) : E2eeInviteJoinStep {
        override fun toString(): String =
            "Preview(workspaceLabel=$workspaceLabel, inviteId=${invite.inviteId})"
    }

    data object Submitting : E2eeInviteJoinStep

    data class AwaitingApproval(
        val workspaceId: String,
        val safetyNumber: String? = null,
    ) : E2eeInviteJoinStep {
        override fun toString(): String =
            "AwaitingApproval(workspaceId=$workspaceId, hasSafetyNumber=${safetyNumber != null})"
    }

    data class Ready(val workspaceId: String) : E2eeInviteJoinStep

    data class Failed(
        val code: String,
        val sanitizedMessage: String? = null,
    ) : E2eeInviteJoinStep {
        override fun toString(): String = "Failed(code=$code)"
    }

    /**
     * Android cannot finish this join (web member offers need a member-join submit path the
     * locked SDK lacks, or the native attempt failed): hand the full HTTPS link to the browser.
     * [webUrl] carries the invite secret in its fragment, so [toString] never prints it.
     */
    data class WebJoinRequired(val webUrl: String) : E2eeInviteJoinStep {
        override fun toString(): String = "WebJoinRequired(webUrl=<redacted>)"
    }
}

/**
 * Controller for `#s=` invite acceptance.
 * Enforces explicit user submission and enters an explicit approval waiting state — never silent auto-approval.
 */
internal class E2eeInviteJoinController(
    private val store: E2eeSessionStore,
    initialInvite: E2eePendingInvite,
    workspaceLabel: String? = null,
    inviterHint: String? = null,
) {
    private var currentInvite: E2eePendingInvite? = initialInvite

    private val mutableStep = MutableStateFlow<E2eeInviteJoinStep>(
        initialInvite.webUrl?.takeIf { initialInvite.requiresWebJoin }?.let { E2eeInviteJoinStep.WebJoinRequired(it) }
            ?: E2eeInviteJoinStep.Preview(
                invite = initialInvite,
                // Never surface unverified query-string workspaceName/inviter hints as facts.
                workspaceLabel = null,
                inviterHint = null,
            ),
    )
    val step: StateFlow<E2eeInviteJoinStep> = mutableStep.asStateFlow()

    fun clearSensitiveState() {
        currentInvite = null
    }

    suspend fun submitJoinRequest() {
        val invite = currentInvite ?: return
        val current = mutableStep.value
        if (current is E2eeInviteJoinStep.Submitting || current is E2eeInviteJoinStep.WebJoinRequired) return
        val gateway = store.commandGateway
        if (gateway == null) {
            mutableStep.value = invite.webUrl?.let { E2eeInviteJoinStep.WebJoinRequired(it) }
                ?: E2eeInviteJoinStep.Failed("e2ee_runtime_unavailable")
            return
        }
        mutableStep.value = E2eeInviteJoinStep.Submitting
        try {
            val workspaceId = gateway.acceptInvite(invite)
            currentInvite = null
            val wsState = store.state(workspaceId)
            mutableStep.value = if (wsState?.kind == E2eeWorkspaceStateKind.READY) {
                E2eeInviteJoinStep.Ready(workspaceId)
            } else {
                E2eeInviteJoinStep.AwaitingApproval(
                    workspaceId = workspaceId,
                    safetyNumber = E2eeRedaction.formatSafetyNumber(wsState?.safetyNumber),
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            val code = if (error is E2eeCommandFailure) error.code else "invite_accept_failed"
            // Retrying the same native path cannot succeed; web can still finish the join.
            mutableStep.value = invite.webUrl?.let { E2eeInviteJoinStep.WebJoinRequired(it) }
                ?: E2eeInviteJoinStep.Failed(
                    code = code,
                    sanitizedMessage = E2eeRedaction.sanitize(error.message),
                )
        }
    }

    fun retryPreview(workspaceLabel: String?, inviterHint: String?) {
        val invite = currentInvite ?: return
        mutableStep.value = E2eeInviteJoinStep.Preview(invite, workspaceLabel = null, inviterHint = null)
    }
}

private val JoinHeroBadgeSize = 64.dp

/**
 * Full-screen Invite Join view for `lody://...#s=` and `https://lody.ai/...#s=` App Links.
 * Displays the invite summary, submits an explicit join request, and enters an explicit approval wait state.
 */
@Composable
internal fun E2eeInviteJoinScreen(
    store: E2eeSessionStore,
    invite: E2eePendingInvite,
    workspaceLabel: String? = null,
    inviterHint: String? = null,
    onBusyChange: (Boolean) -> Unit = {},
    onClose: () -> Unit,
    onOpenWorkspace: (workspaceId: String) -> Unit = { onClose() },
    onOpenInWeb: ((url: String) -> Boolean)? = null,
) {
    val colors = LodyTheme.colors
    val tasks = rememberCoroutineScope()
    val context = LocalContext.current
    val openInWeb = onOpenInWeb ?: { url -> InviteWebHandoff.open(context, url) }
    var webOpenFailed by remember { mutableStateOf(false) }

    E2eeSecureWindowEffect()
    val controller = remember(store, invite.inviteId) {
        E2eeInviteJoinController(
            store = store,
            initialInvite = invite,
            workspaceLabel = workspaceLabel,
            inviterHint = inviterHint,
        )
    }
    val step by controller.step.collectAsState()
    val workspaceStates by store.states.collectAsState()

    DisposableEffect(controller) {
        onDispose { controller.clearSensitiveState() }
    }

    val isSubmitting = step is E2eeInviteJoinStep.Submitting
    LaunchedEffect(isSubmitting) {
        onBusyChange(isSubmitting)
    }
    DisposableEffect(Unit) {
        onDispose { onBusyChange(false) }
    }
    BackHandler(enabled = isSubmitting) { /* Wait for invite submission to finish. */ }

    val pageColor = colors.bgGrouped
    Scaffold(
        containerColor = pageColor,
        topBar = {
            LodyGlassPageHeader(
                title = stringResource(R.string.e2ee_invite_title),
                backLabel = stringResource(R.string.settings_agent_cancel),
                navigationIcon = LodyIcons.Close,
                onBack = { if (!isSubmitting) onClose() },
                backEnabled = !isSubmitting,
            )
        },
    ) { padding ->
        CompositionLocalProvider(LocalLodyBackdrop provides null, LocalLodyGlassPage provides pageColor) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = padding.calculateTopPadding())
                    .verticalScroll(rememberScrollState())
                    .padding(
                        start = LodyLayout.screenPaddingX,
                        end = LodyLayout.screenPaddingX,
                        top = LodySpacing.xl,
                        bottom = padding.calculateBottomPadding() + LodySpacing.xxl,
                    )
                    .navigationBarsPadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(LodyLayout.sectionGap),
            ) {
                when (val current = step) {
                    is E2eeInviteJoinStep.Preview -> {
                        Box(
                            modifier = Modifier
                                .size(JoinHeroBadgeSize)
                                .clip(CircleShape)
                                .background(colors.accentSubtle),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = LodyIcons.Lock,
                                contentDescription = null,
                                tint = colors.accentOnSubtle,
                                modifier = Modifier.size(LodyIconSize.xl),
                            )
                        }

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                        ) {
                            Text(
                                text = stringResource(R.string.e2ee_invite_summary_heading),
                                style = LodyTheme.typography.title,
                                color = colors.textPrimary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.semantics { heading() },
                            )
                            Text(
                                text = stringResource(R.string.e2ee_invite_summary_subtitle),
                                style = LodyTheme.typography.bodySmall,
                                color = colors.textSecondary,
                                textAlign = TextAlign.Center,
                            )
                        }

                        LodyFormSection(
                            header = stringResource(R.string.e2ee_invite_details_header),
                            footer = stringResource(R.string.e2ee_invite_explicit_approval_note),
                        ) {
                            SummaryDetailRow(
                                label = stringResource(R.string.e2ee_invite_workspace_label),
                                value = stringResource(R.string.e2ee_invite_workspace_encrypted),
                            )
                            current.invite.workspaceId?.takeIf { it.isNotBlank() }?.let { wsId ->
                                LodyFormDivider()
                                SummaryDetailRow(
                                    label = stringResource(R.string.e2ee_invite_workspace_id_label),
                                    value = wsId,
                                )
                            }
                            LodyFormDivider()
                            SummaryDetailRow(
                                label = stringResource(R.string.e2ee_invite_id_label),
                                value = current.invite.inviteId,
                            )
                        }

                        LodyGlassCapsuleButton(
                            text = stringResource(R.string.e2ee_invite_submit_action),
                            onClick = { tasks.launch { controller.submitJoinRequest() } },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("e2ee-invite-submit-button"),
                        )
                    }

                    E2eeInviteJoinStep.Submitting -> {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = LodySpacing.xxl),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(LodySpacing.md),
                        ) {
                            LodyLoadingIndicator(Modifier.size(LodySize.controlMd), color = colors.accentDefault)
                            Text(
                                text = stringResource(R.string.e2ee_invite_submitting),
                                style = LodyTheme.typography.bodySmall,
                                color = colors.textSecondary,
                            )
                        }
                    }

                    is E2eeInviteJoinStep.AwaitingApproval -> {
                        val liveState = workspaceStates[current.workspaceId]
                        val liveSafety = E2eeRedaction.formatSafetyNumber(liveState?.safetyNumber) ?: current.safetyNumber
                        val isReadyNow = liveState?.kind == E2eeWorkspaceStateKind.READY

                        LaunchedEffect(isReadyNow) {
                            if (isReadyNow) {
                                onOpenWorkspace(current.workspaceId)
                            }
                        }

                        Box(
                            modifier = Modifier
                                .size(JoinHeroBadgeSize)
                                .clip(CircleShape)
                                .background(colors.warningSubtle),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = LodyIcons.StateWaiting,
                                contentDescription = null,
                                tint = colors.warningOnSubtle,
                                modifier = Modifier.size(LodyIconSize.xl),
                            )
                        }

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                        ) {
                            Text(
                                text = stringResource(R.string.e2ee_invite_waiting_title),
                                style = LodyTheme.typography.title,
                                color = colors.textPrimary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .semantics { heading() }
                                    .testTag("e2ee-invite-waiting-title"),
                            )
                            Text(
                                text = stringResource(R.string.e2ee_invite_waiting_message),
                                style = LodyTheme.typography.bodySmall,
                                color = colors.textSecondary,
                                textAlign = TextAlign.Center,
                            )
                        }

                        if (!liveSafety.isNullOrBlank()) {
                            LodyFormSection(
                                header = stringResource(R.string.e2ee_gate_safety_number_label),
                                footer = stringResource(R.string.e2ee_gate_safety_number_hint),
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(LodySpacing.lg),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Text(
                                        text = liveSafety,
                                        style = LodyTheme.typography.code,
                                        color = colors.textPrimary,
                                        textAlign = TextAlign.Center,
                                        modifier = Modifier.testTag("e2ee-invite-safety-number"),
                                    )
                                }
                            }
                        }

                        LodyGlassCapsuleButton(
                            text = stringResource(R.string.e2ee_invite_open_workspace),
                            onClick = { onOpenWorkspace(current.workspaceId) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    is E2eeInviteJoinStep.Ready -> {
                        LodyFormSection {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(LodySpacing.lg),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(LodySpacing.md),
                            ) {
                                Icon(LodyIcons.StateDone, contentDescription = null, tint = colors.successDefault, modifier = Modifier.size(LodyIconSize.md))
                                Text(
                                    text = stringResource(R.string.e2ee_invite_ready_message),
                                    style = LodyTheme.typography.body,
                                    color = colors.textPrimary,
                                )
                            }
                        }
                        LodyGlassCapsuleButton(
                            text = stringResource(R.string.e2ee_invite_open_workspace),
                            onClick = { onOpenWorkspace(current.workspaceId) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    is E2eeInviteJoinStep.WebJoinRequired -> {
                        Box(
                            modifier = Modifier
                                .size(JoinHeroBadgeSize)
                                .clip(CircleShape)
                                .background(colors.accentSubtle),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = LodyIcons.ExternalLink,
                                contentDescription = null,
                                tint = colors.accentOnSubtle,
                                modifier = Modifier.size(LodyIconSize.xl),
                            )
                        }
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(LodySpacing.sm),
                            modifier = Modifier.testTag("e2ee-invite-web-required"),
                        ) {
                            Text(
                                text = stringResource(R.string.e2ee_invite_web_title),
                                style = LodyTheme.typography.title,
                                color = colors.textPrimary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.semantics { heading() },
                            )
                            Text(
                                text = stringResource(R.string.e2ee_invite_web_message),
                                style = LodyTheme.typography.bodySmall,
                                color = colors.textSecondary,
                                textAlign = TextAlign.Center,
                            )
                        }
                        if (webOpenFailed) {
                            LodyFormNotice(
                                lines = listOf(stringResource(R.string.e2ee_invite_web_open_failed)),
                                tone = LodyNoticeTone.Danger,
                            )
                        }
                        LodyGlassCapsuleButton(
                            text = stringResource(R.string.e2ee_invite_open_web),
                            onClick = {
                                webOpenFailed = !openInWeb(current.webUrl)
                                if (!webOpenFailed) onClose()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("e2ee-invite-open-web"),
                        )
                    }

                    is E2eeInviteJoinStep.Failed -> {
                        val errorText = when {
                            current.code == UniFfiMobileClientFactory.RUST_NATIVE_UNAVAILABLE_CODE ||
                                (current.code == "e2ee_runtime_unavailable" && !UniFfiMobileClientFactory.isNativeLibraryAvailable()) ->
                                stringResource(R.string.workspace_e2ee_native_unavailable)
                            current.sanitizedMessage != null -> current.sanitizedMessage
                            else -> stringResource(R.string.e2ee_invite_failed_message)
                        }
                        LodyFormNotice(
                            lines = listOf(errorText),
                            tone = LodyNoticeTone.Danger,
                            modifier = Modifier.testTag("e2ee-invite-error"),
                        )
                        LodyGlassCapsuleButton(
                            text = stringResource(R.string.e2ee_gate_action_retry),
                            onClick = { controller.retryPreview(workspaceLabel, inviterHint) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryDetailRow(label: String, value: String) {
    val colors = LodyTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = LodyTheme.typography.bodySmall,
            color = colors.textSecondary,
        )
        Text(
            text = value,
            style = LodyTheme.typography.body,
            color = colors.textPrimary,
        )
    }
}
