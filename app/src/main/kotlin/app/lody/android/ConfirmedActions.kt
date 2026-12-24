package app.lody.android

import android.widget.Toast
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Runs what the user confirmed after its sheet or dialog has already closed.
 *
 * The write belongs to [owner], which outlives the page, so leaving the page never cancels it.
 * While the page is shown a failure is offered back through [offer] with its action (Edit, Retry);
 * afterwards nothing is left to act on and [notify] only says what failed.
 */
internal class ConfirmedActions(
    private val owner: CoroutineScope,
    private val offer: suspend (message: String, action: String?) -> Boolean,
    private val notify: (message: String) -> Unit,
) {
    private var shown = true

    /** The page is gone: results no longer navigate or touch its state. */
    fun leave() { shown = false }

    fun enter() { shown = true }

    /** A failure nobody can act on from here. */
    fun report(message: String) {
        owner.launch { if (shown) offer(message, null) else notify(message) }
    }

    fun run(
        failure: (Exception) -> String,
        action: String? = null,
        /** The page itself shows the failure while it is there. */
        silent: () -> Boolean = { false },
        onAction: () -> Unit = {},
        onFailure: (Exception) -> Unit = {},
        onSuccess: () -> Unit = {},
        block: suspend () -> Unit,
    ) {
        owner.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val message = failure(error)
                if (!shown) {
                    notify(message)
                } else {
                    onFailure(error)
                    if (!silent() && offer(message, action) && shown) onAction()
                }
                return@launch
            }
            if (shown) onSuccess()
        }
    }
}

@Composable
internal fun rememberConfirmedActions(snackbar: SnackbarHostState): ConfirmedActions {
    val context = LocalContext.current.applicationContext
    val page = rememberCoroutineScope()
    val actions = remember(context, snackbar) {
        ConfirmedActions(
            // A preview or a test host has no application; its page is then the longest owner there is.
            owner = (context as? LodyApplication)?.applicationScope ?: page,
            offer = { message, action ->
                val duration = if (action == null) SnackbarDuration.Short else SnackbarDuration.Long
                snackbar.showSnackbar(message, action, duration = duration) == SnackbarResult.ActionPerformed
            },
            notify = { message -> Toast.makeText(context, message, Toast.LENGTH_LONG).show() },
        )
    }
    DisposableEffect(actions) {
        actions.enter()
        onDispose { actions.leave() }
    }
    return actions
}
