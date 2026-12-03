package app.lody.android.chat

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.lody.android.R
import app.lody.android.designsystem.*
import app.lody.android.runtime.GenerateSessionTitleErrorCode
import app.lody.android.runtime.GeneratedSessionTitleResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Availability and title normalization policy for AI-assisted session title regeneration. */
internal object SessionTitleRegeneration {
    const val CAPABILITY = "sessionTitleRegeneration"
    const val MAX_TITLE_LENGTH = 200
    private val NEWLINE_REGEX = Regex("[\\r\\n]+")

    enum class Availability {
        Available,
        Archived,
        Offline,
        Unsupported,
    }

    fun availability(
        archived: Boolean,
        machineId: String,
        machineOnline: Boolean?,
        capabilities: Map<String, Int>,
    ): Availability {
        if (archived) return Availability.Archived
        if (machineId.isBlank()) return Availability.Unsupported
        if (machineOnline == false) return Availability.Offline
        if ((capabilities[CAPABILITY] ?: 0) < 1) return Availability.Unsupported
        return Availability.Available
    }

    fun sanitizeTitle(raw: String): String? {
        val normalized = raw.replace(NEWLINE_REGEX, " ").trim()
        if (normalized.isEmpty()) return null
        return normalized.take(MAX_TITLE_LENGTH)
    }
}

/** Conversation rename target shared by Home long-press menus and the conversation More menu. */
internal data class RenameSessionTarget(
    val id: String,
    val title: String,
    val machineId: String,
    val archived: Boolean,
)

/** Shared save launcher for conversation rename dialogs so screens handle errors consistently. */
internal fun CoroutineScope.launchSessionRename(
    snackbar: SnackbarHostState,
    failedMessage: String,
    save: suspend () -> Unit,
) {
    launch {
        try {
            save()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            snackbar.showSnackbar(failedMessage)
        }
    }
}

private sealed interface AiTitleState {
    data object Idle : AiTitleState
    data class Generating(val requestId: Long, val job: Job) : AiTitleState
    data class Error(val message: String) : AiTitleState
    data object Dismissed : AiTitleState
}

/**
 * Conversation rename dialog with a trailing AI sparkle action that regenerates a candidate title
 * from recent history and fills only the editable draft; saving stays an explicit user action.
 */
@Composable
internal fun RenameSessionDialog(
    target: RenameSessionTarget,
    machineOnline: Boolean?,
    machineCapabilities: Map<String, Int>,
    onGenerateTitle: (suspend (String) -> GeneratedSessionTitleResult)?,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    val colors = LodyTheme.colors
    val scope = rememberCoroutineScope()
    var draft by remember(target.id) { mutableStateOf(target.title.take(SessionTitleRegeneration.MAX_TITLE_LENGTH)) }
    var aiState by remember(target.id) { mutableStateOf<AiTitleState>(AiTitleState.Idle) }
    var nextRequestId by remember(target.id) { mutableLongStateOf(0L) }

    val availability = remember(target.archived, target.machineId, machineOnline, machineCapabilities, onGenerateTitle) {
        if (onGenerateTitle == null) SessionTitleRegeneration.Availability.Unsupported
        else SessionTitleRegeneration.availability(
            archived = target.archived,
            machineId = target.machineId,
            machineOnline = machineOnline,
            capabilities = machineCapabilities,
        )
    }

    val offlineHint = stringResource(R.string.session_rename_ai_offline)
    val unsupportedHint = stringResource(R.string.session_rename_ai_unsupported)
    val archivedHint = stringResource(R.string.session_rename_ai_archived)
    val emptyHistoryError = stringResource(R.string.session_rename_ai_empty_history)
    val failedError = stringResource(R.string.session_rename_ai_failed)
    val timeoutError = stringResource(R.string.session_rename_ai_timeout)
    val unavailableError = stringResource(R.string.session_rename_ai_unavailable)
    val generatingLabel = stringResource(R.string.session_rename_ai_generating)
    val generateLabel = stringResource(R.string.session_rename_ai_generate)

    fun cancelAndMarkDismissed() {
        val previous = aiState
        aiState = AiTitleState.Dismissed
        if (previous is AiTitleState.Generating) {
            previous.job.cancel()
        }
    }

    fun dismissAndCancel() {
        cancelAndMarkDismissed()
        onDismiss()
    }

    DisposableEffect(target.id) {
        onDispose {
            cancelAndMarkDismissed()
        }
    }

    fun errorForCode(code: GenerateSessionTitleErrorCode): String = when (code) {
        GenerateSessionTitleErrorCode.EmptyHistory -> emptyHistoryError
        GenerateSessionTitleErrorCode.SessionArchived -> archivedHint
        GenerateSessionTitleErrorCode.Unsupported -> unsupportedHint
        GenerateSessionTitleErrorCode.Timeout -> timeoutError
        GenerateSessionTitleErrorCode.ProviderUnavailable,
        GenerateSessionTitleErrorCode.MachineAccessDenied,
        GenerateSessionTitleErrorCode.SessionNotFound,
        -> unavailableError
        GenerateSessionTitleErrorCode.GenerationFailed,
        GenerateSessionTitleErrorCode.InternalError,
        GenerateSessionTitleErrorCode.Cancelled,
        -> failedError
    }

    fun startGenerate() {
        val generator = onGenerateTitle ?: return
        if (availability != SessionTitleRegeneration.Availability.Available) return
        if (aiState is AiTitleState.Generating || aiState is AiTitleState.Dismissed) return
        val requestId = ++nextRequestId
        val job = scope.launch {
            try {
                val result = generator(target.id)
                val current = aiState
                if (current !is AiTitleState.Generating || current.requestId != requestId) return@launch
                aiState = when (result) {
                    is GeneratedSessionTitleResult.Ready -> {
                        val candidate = SessionTitleRegeneration.sanitizeTitle(result.title)
                        if (candidate != null) {
                            draft = candidate
                            AiTitleState.Idle
                        } else {
                            AiTitleState.Error(failedError)
                        }
                    }
                    is GeneratedSessionTitleResult.Failed -> {
                        if (result.code == GenerateSessionTitleErrorCode.Cancelled) AiTitleState.Idle
                        else AiTitleState.Error(errorForCode(result.code))
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                val current = aiState
                if (current is AiTitleState.Generating && current.requestId == requestId) {
                    aiState = AiTitleState.Error(failedError)
                }
            }
        }
        aiState = AiTitleState.Generating(requestId = requestId, job = job)
    }

    val generating = aiState is AiTitleState.Generating
    val errorMessage = (aiState as? AiTitleState.Error)?.message
    val sanitized = SessionTitleRegeneration.sanitizeTitle(draft)
    val canGenerate = !generating && availability == SessionTitleRegeneration.Availability.Available
    val disabledReason = when (availability) {
        SessionTitleRegeneration.Availability.Available -> null
        SessionTitleRegeneration.Availability.Archived -> archivedHint
        SessionTitleRegeneration.Availability.Offline -> offlineHint
        SessionTitleRegeneration.Availability.Unsupported -> unsupportedHint
    }

    fun submitSave() {
        if (generating) return
        val next = SessionTitleRegeneration.sanitizeTitle(draft) ?: return
        cancelAndMarkDismissed()
        onSave(next)
    }

    AlertDialog(
        onDismissRequest = ::dismissAndCancel,
        containerColor = colors.bgOverlay,
        title = { Text(stringResource(R.string.session_action_rename)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(LodySpacing.xs)) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = {
                        draft = it.take(SessionTitleRegeneration.MAX_TITLE_LENGTH)
                        if (aiState is AiTitleState.Error) aiState = AiTitleState.Idle
                    },
                    enabled = !generating,
                    singleLine = false,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(stringResource(R.string.session_rename_placeholder)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submitSave() }),
                    trailingIcon = {
                        IconButton(
                            onClick = ::startGenerate,
                            enabled = canGenerate,
                        ) {
                            if (generating) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(LodyIconSize.sm),
                                    strokeWidth = 2.dp,
                                    color = colors.textSecondary,
                                )
                            } else {
                                Icon(
                                    imageVector = LodyIcons.Sparkles,
                                    contentDescription = generateLabel,
                                    tint = if (canGenerate) colors.iconPrimary else colors.textDisabled,
                                    modifier = Modifier.size(LodyIconSize.sm),
                                )
                            }
                        }
                    },
                )
                val statusText = when {
                    errorMessage != null -> errorMessage
                    generating -> generatingLabel
                    else -> disabledReason
                }
                if (statusText != null) {
                    Text(
                        text = statusText,
                        style = LodyTheme.typography.footnote,
                        color = if (errorMessage != null) colors.dangerDefault else colors.textSecondary,
                    )
                }
            }
        },
        confirmButton = {
            LodyTextButton(
                onClick = ::submitSave,
                enabled = !generating && sanitized != null,
            ) {
                Text(stringResource(R.string.status_section_save))
            }
        },
        dismissButton = {
            LodyTextButton(onClick = ::dismissAndCancel) {
                Text(stringResource(R.string.status_cancel))
            }
        },
    )
}
