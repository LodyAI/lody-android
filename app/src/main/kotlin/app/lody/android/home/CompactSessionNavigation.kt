package app.lody.android.home

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import app.lody.android.auth.Workspace
import app.lody.android.navigation.BackGestureContent
import app.lody.android.navigation.pushTransition
import app.lody.android.navigation.rememberBackGesture

@Composable
internal fun CompactSessionNavigation(
    userId: String,
    workspace: Workspace?,
    route: String,
    selectedId: String?,
    e2eeFlowBusy: Boolean,
    onBack: () -> Unit,
    home: @Composable () -> Unit,
    conversation: @Composable (String) -> Unit,
    createSession: @Composable (Workspace) -> Unit,
    createWorkspace: @Composable () -> Unit,
    e2eeFlow: @Composable () -> Unit,
    connecting: Boolean = false,
    connect: @Composable () -> Unit = {},
    /** The chat under the open one, and the chat a return just left ([ConversationStack]). */
    coveredId: String? = null,
    returnedFrom: String? = null,
) {
    // AnimatedContent keeps outgoing pages and a gesture can hold a preview. Drop both
    // on a scope change so a previous session never renders against the new workspace.
    key(userId, workspace?.id) {
        val back = rememberBackGesture(
            enabled = !isRoot(route) && !(route == CompactSessionRoute.E2EE_FLOW && e2eeFlowBusy),
            pages = { CompactSessionRoute.backTarget(route, selectedId, connecting, coveredId)?.let { route to it } },
            onBack = onBack,
        )
        BackGestureContent(
            route, back, isRoot = ::isRoot, modifier = Modifier.fillMaxSize(),
            transitionSpec = { pushTransition(popping = CompactSessionRoute.isPop(initialState, targetState, returnedFrom)) },
            label = "session-navigation",
        ) { destination ->
            // Only Home owns the list's SaveableStateProvider, even with no workspace.
            when (destination) {
                CompactSessionRoute.HOME -> home()
                CompactSessionRoute.CONNECT -> connect()
                CompactSessionRoute.E2EE_FLOW -> e2eeFlow()
                CompactSessionRoute.CREATE_WORKSPACE -> createWorkspace()
                CompactSessionRoute.CREATE -> if (workspace != null) createSession(workspace)
                else -> if (workspace != null) conversation(destination)
            }
        }
    }
}

private fun isRoot(route: String) = route == CompactSessionRoute.HOME || route == CompactSessionRoute.CONNECT
