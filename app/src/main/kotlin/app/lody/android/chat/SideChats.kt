package app.lody.android.chat

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import app.lody.android.ConfirmedActions
import app.lody.android.LodyApplication
import app.lody.android.R
import app.lody.android.runtime.CatalogSession
import app.lody.android.runtime.ForkSessionResult
import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.SessionMessage
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The Side Chats to list, how to start one (null while the conversation cannot) and how to close one. */
internal class SideChatActions(
    val open: List<CatalogSession>,
    val start: (() -> Unit)?,
    val close: (String) -> Unit,
)

private class SideChatRejected(val messageRes: Int) : Exception()

/** The fork answers before the catalog revision that lists the new conversation. */
private const val SIDE_CHAT_LISTING_MILLIS = 3_000L

/**
 * Side Chats of the conversation. Starting one forks its latest finished reply and opens the result
 * over this page, unless the user has moved on. Closing one leaves at once: it also stops the agent,
 * which can take a while, and a failed close brings the row back.
 */
@Composable
internal fun rememberSideChatActions(
    repository: ChatRepository,
    scope: RuntimeScope,
    id: String,
    context: ChatContext,
    messages: List<SessionMessage>,
    /** The conversation takes writes now and is the page on top. */
    enabled: Boolean,
    confirmed: ConfirmedActions,
    snackbar: SnackbarHostState,
    onOpen: (String) -> Unit,
    onLeave: () -> Unit,
): SideChatActions {
    val resources = LocalResources.current
    val page = rememberCoroutineScope()
    val application = LocalContext.current.applicationContext as? LodyApplication
    var starting by remember(scope, id) { mutableStateOf(false) }
    var closing by remember(scope, id) { mutableStateOf(emptySet<String>()) }
    val sessions by rememberUpdatedState(context.relatedSessions)
    val onTop by rememberUpdatedState(enabled)
    val openChat by rememberUpdatedState(onOpen)
    val session = context.session
    val turnId = messages.lastOrNull { it.role == "assistant" && !it.streaming }?.id
    val canStart = enabled && turnId != null && session != null && !session.isSideChat && !session.archived &&
        !session.isTabClosed && !context.readOnly && application?.createsSideChats() == true
    val start: () -> Unit = {
        if (!starting && turnId != null) {
            starting = true
            val target = UUID.randomUUID().toString()
            page.launch { snackbar.showSnackbar(resources.getString(R.string.chat_side_chat_opening)) }
            confirmed.run(
                failure = { resources.getString((it as? SideChatRejected)?.messageRes ?: R.string.message_unknown) },
                onFailure = { starting = false },
                onSuccess = {
                    page.launch {
                        val listed = withTimeoutOrNull(SIDE_CHAT_LISTING_MILLIS) {
                            snapshotFlow { sessions.any { it.id == target } }.first { it }
                        }
                        starting = false
                        if (listed == true && onTop) openChat(target)
                    }
                },
            ) {
                when (val result = repository.forkSession(scope, id, turnId, targetSessionId = target, sideChat = true)) {
                    ForkSessionResult.Created -> Unit
                    is ForkSessionResult.Rejected -> throw SideChatRejected(forkUnavailableMessageRes(result.reason))
                    is ForkSessionResult.Ready, is ForkSessionResult.ConfirmationRequired, ForkSessionResult.Unknown ->
                        throw SideChatRejected(R.string.message_unknown)
                }
            }
        }
    }
    val close: (String) -> Unit = { target ->
        if (target !in closing) {
            closing = closing + target
            if (target == id) onLeave()
            confirmed.run(
                failure = { resources.getString(R.string.chat_tab_change_failed) },
                onFailure = { closing = closing - target },
                onSuccess = { closing = closing - target },
            ) {
                if (!repository.setTabClosed(scope, target, true)) {
                    confirmed.report(resources.getString(R.string.chat_side_chat_stop_failed))
                }
            }
        }
    }
    return SideChatActions(context.sideChats.filter { it.id !in closing }, start.takeIf { canStart }, close)
}
