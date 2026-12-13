package app.lody.android.diagnostics

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.lody.android.chat.AutoDeliveryPullRequestOption
import app.lody.android.chat.AutoDeliveryStartSheet
import app.lody.android.chat.AutomationDetailSheet
import app.lody.android.chat.AutomationNoteItem
import app.lody.android.chat.AutomationPresentation
import app.lody.android.chat.AutomationSettingsSheet
import app.lody.android.chat.ChatActionBar
import app.lody.android.chat.ChatEntry
import app.lody.android.chat.ChatTranscript
import app.lody.android.chat.MarkdownBlocks
import app.lody.android.chat.SessionInfoBar
import app.lody.android.chat.TurnIdentity
import app.lody.android.designsystem.LodySpacing
import app.lody.android.designsystem.LodyTheme
import app.lody.android.runtime.AutoDeliverMergeMethod
import app.lody.android.runtime.AutoDeliveryState
import app.lody.android.runtime.AutomationAutoDeliverOptions
import app.lody.android.runtime.AutomationCompactWhenIdle
import app.lody.android.runtime.AutomationSettings
import app.lody.android.runtime.AutomationWait
import app.lody.android.runtime.AutomationWaitContinuation
import app.lody.android.runtime.CatalogAutoDelivery
import app.lody.android.runtime.CatalogPullRequest
import app.lody.android.runtime.CatalogSession

/**
 * Debug-only offline preview of Lody Automation status chips, stopped nudge card, detail sheets,
 * settings sheet (with quota-recovery capability gating), PR action bar, and Auto delivery start sheet.
 *
 * adb shell am start -n ai.lody.android/app.lody.android.diagnostics.AutomationProbeActivity --es mode transcript
 * adb shell am start -n ai.lody.android/app.lody.android.diagnostics.AutomationProbeActivity --es mode detail
 * adb shell am start -n ai.lody.android/app.lody.android.diagnostics.AutomationProbeActivity --es mode wait-detail
 * adb shell am start -n ai.lody.android/app.lody.android.diagnostics.AutomationProbeActivity --es mode settings
 * adb shell am start -n ai.lody.android/app.lody.android.diagnostics.AutomationProbeActivity --es mode start
 */
class AutomationProbeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val mode = intent.getStringExtra("mode") ?: "transcript"
        setContent {
            LodyTheme {
                AutomationProbeScreen(initialMode = mode)
            }
        }
    }
}

@Composable
private fun AutomationProbeScreen(initialMode: String) {
    val context = LocalContext.current
    val nowMs = remember { System.currentTimeMillis() }
    val autoDelivery = remember(initialMode) {
        if (initialMode == "start") null
        else CatalogAutoDelivery(
            state = AutoDeliveryState.Fix,
            attempt = 2,
            prUrl = "https://github.com/LodyAI/Lody/pull/31",
            prIndex = 1,
            prTotal = 2,
            updatedAt = nowMs,
        )
    }
    var waits by remember {
        mutableStateOf(
            listOf(
                AutomationWait(
                    id = "preview-wait-ci",
                    sessionId = "preview-session",
                    reason = "Wait for CI checks to pass before merging PR #31",
                    state = "waiting",
                    nextCheckAt = nowMs + 185_000L,
                    expiresAt = nowMs + 3_600_000L,
                ),
                AutomationWait(
                    id = "preview-wait-blocked",
                    sessionId = "preview-session",
                    reason = "Resume review follow-up after sub-session completes",
                    state = "matched",
                    nextCheckAt = nowMs,
                    expiresAt = nowMs + 7_200_000L,
                    continuation = AutomationWaitContinuation(state = "blocked", reason = "target_stopped"),
                ),
            ),
        )
    }
    var settings by remember(initialMode) {
        mutableStateOf(
            AutomationSettings(
                recoverCapacity = initialMode != "settings",
                archiveAfterMerge = true,
                compactWhenIdleEnabled = true,
                compactWhenIdle = AutomationCompactWhenIdle(
                    contextTokens = 300_000,
                    cacheTtlMs = 600_000,
                    leadTimeMs = 60_000,
                ),
                autoDeliverEnabled = initialMode != "start",
                autoDeliver = if (initialMode == "start") null else AutomationAutoDeliverOptions(
                    fixCi = true,
                    resolveConflicts = true,
                    merge = false,
                    mergeMethod = AutoDeliverMergeMethod.Squash,
                ),
            ),
        )
    }
    val notes = remember(autoDelivery, waits) {
        AutomationPresentation.buildNotes(
            context = context,
            autoDelivery = autoDelivery,
            waits = waits,
            statusUnavailable = false,
        )
    }
    var selectedNote by remember(initialMode, notes) {
        mutableStateOf<AutomationNoteItem?>(
            when (initialMode) {
                "detail" -> notes.firstOrNull()
                "wait-detail" -> notes.lastOrNull()
                else -> null
            },
        )
    }
    var showSettings by remember(initialMode) { mutableStateOf(initialMode == "settings") }
    var showStart by remember(initialMode) { mutableStateOf(initialMode == "start") }

    val openPullRequests = remember {
        listOf(
            AutoDeliveryPullRequestOption("https://github.com/LodyAI/Lody/pull/31", "LodyAI/Lody#31"),
            AutoDeliveryPullRequestOption("https://github.com/LodyAI/lody-android/pull/128", "LodyAI/lody-android#128"),
        )
    }
    val infoBar = remember(initialMode, settings) {
        val sampleSession = CatalogSession(
            id = "preview-session",
            title = "Fix CI on PR #31",
            status = "idle",
            archived = false,
            pinned = false,
            projectId = "github:LodyAI/Lody",
            createdAt = "2026-12-01T00:00:00Z",
            machineId = "preview-mac",
            branchName = "fix/mobile-automation-status",
            pullRequests = listOf(
                CatalogPullRequest(
                    repository = "LodyAI/Lody",
                    number = 31,
                    status = "open",
                    ci = "f",
                    url = "https://github.com/LodyAI/Lody/pull/31",
                ),
            ),
        )
        SessionInfoBar.of(
            sampleSession,
            repository = "LodyAI/Lody",
            busy = false,
            canAutoDeliver = true,
        )
    }

    val entries = remember {
        listOf(
            ChatEntry.User(
                id = "u-1",
                text = "Fix the failing CI check on PR #31 and keep watching until green.",
                who = TurnIdentity("User"),
            ),
            ChatEntry.Assistant.prose(
                id = "a-1",
                markdown = MarkdownBlocks(
                    blocks = listOf(
                        "I pushed the fix for the flaky test and updated the automation watch on PR #31. Lody Automation is tracking CI and will continue once the checks finish.",
                    ),
                    streaming = false,
                ),
                who = TurnIdentity("Assistant"),
            ),
        )
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(LodyTheme.colors.bgBase)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Column(Modifier.fillMaxSize()) {
            Text(
                text = "Fix CI on PR #31",
                style = LodyTheme.typography.headline,
                color = LodyTheme.colors.textPrimary,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = LodySpacing.lg, vertical = LodySpacing.md),
            )
            ChatTranscript(
                entries = entries,
                automationNotes = notes,
                onAutomationNoteClick = { selectedNote = it },
                onAutomationNoteResume = { _ -> },
                onAutomationNoteSecondaryAction = { _ -> },
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                modifier = Modifier.weight(1f),
            )
            Box(Modifier.fillMaxWidth().padding(horizontal = LodySpacing.md, vertical = LodySpacing.sm)) {
                ChatActionBar(
                    bar = infoBar,
                    onAction = { action ->
                        if (action == SessionInfoBar.Action.AutoDeliver) showStart = true
                    },
                    onCopied = {},
                )
            }
        }

        selectedNote?.let { note ->
            AutomationDetailSheet(
                note = note,
                settings = settings,
                supported = true,
                canMutate = true,
                busy = false,
                onDismiss = { selectedNote = null },
                onOpenPullRequest = {},
                onUpdateAutoDeliver = { next ->
                    settings = if (next == null) {
                        settings.copy(autoDeliverEnabled = false, autoDeliver = null)
                    } else {
                        settings.copy(autoDeliverEnabled = true, autoDeliver = next)
                    }
                },
                onCancelWait = { id ->
                    waits = waits.filterNot { it.id == id }
                    selectedNote = null
                },
                onResume = { selectedNote = null },
                onOpenSettings = {
                    selectedNote = null
                    showSettings = true
                },
            )
        }

        if (showSettings) {
            AutomationSettingsSheet(
                settings = settings,
                unavailable = false,
                canMutate = true,
                busy = false,
                recoverCapacitySupported = false,
                onDismiss = { showSettings = false },
                onConfigure = { patch ->
                    settings = settings.copy(
                        recoverCapacity = patch.recoverCapacity ?: settings.recoverCapacity,
                        archiveAfterMerge = patch.archiveAfterMerge ?: settings.archiveAfterMerge,
                        compactWhenIdleEnabled = patch.compactWhenIdleEnabled ?: settings.compactWhenIdleEnabled,
                        compactWhenIdle = patch.compactWhenIdle ?: settings.compactWhenIdle,
                        autoDeliverEnabled = patch.autoDeliverEnabled ?: settings.autoDeliverEnabled,
                        autoDeliver = if (patch.autoDeliverEnabled == false) null else (patch.autoDeliver ?: settings.autoDeliver),
                    )
                },
            )
        }

        if (showStart) {
            AutoDeliveryStartSheet(
                openPullRequests = openPullRequests,
                busy = false,
                onDismiss = { showStart = false },
                onStart = { opts ->
                    settings = settings.copy(autoDeliverEnabled = true, autoDeliver = opts)
                    showStart = false
                },
            )
        }
    }
}
