package app.lody.android.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.lody.android.auth.AuthState
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.catalog.CatalogState
import app.lody.android.cloud.MachinePairingState
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Main-thread owner. Account and workspace changes are observed even with no Home activity. */
internal class HomeMachinePairingOwner(
    private val tasks: CoroutineScope,
    auth: StateFlow<AuthState>,
    catalog: StateFlow<CatalogState>,
    private val connect: (RuntimeScope, Flow<Boolean>) -> Flow<MachinePairingState>,
) {
    var current by mutableStateOf<HomeOnboardingPairing?>(null)
        private set

    init {
        tasks.launch {
            combine(auth, catalog) { identity, selection ->
                val workspace = selection.workspace
                val user = identity.account
                if (identity.verified && user != null && workspace?.contentMode == WorkspaceContentMode.PLAINTEXT &&
                    user.workspaces.any { it.id == workspace.id && it.contentMode == WorkspaceContentMode.PLAINTEXT }
                ) RuntimeScope(user.id, workspace.id) else null
            }.distinctUntilChanged().collect { scope ->
                clear()
                current = scope?.let { HomeOnboardingPairing(it, tasks, connect) }
            }
        }
    }

    fun clear(): Job? {
        val retiring = current?.close()
        current = null
        return retiring
    }
}

/** Retains the command in memory for one verified workspace. Only polling depends on visibility. */
internal class HomeOnboardingPairing(
    val scope: RuntimeScope,
    private val tasks: CoroutineScope,
    private val connect: (RuntimeScope, Flow<Boolean>) -> Flow<MachinePairingState>,
) {
    private val visibleGuides = MutableStateFlow(0)
    private val visible = visibleGuides.map { it > 0 }.distinctUntilChanged()
    private var request: Job? = null
    private var closed = false
    var state by mutableStateOf<MachinePairingState>(MachinePairingState.Loading)
        private set
    var keepGuide by mutableStateOf(false)
        private set
    var attempt by mutableIntStateOf(0)
        private set

    fun enterGuide() {
        visibleGuides.value++
        if (request == null && state == MachinePairingState.Loading) generate()
    }

    fun leaveGuide() {
        visibleGuides.value--
    }

    fun generate() {
        if (closed) return
        val generation = ++attempt
        request?.cancel()
        state = MachinePairingState.Loading
        request = tasks.launch {
            connect(scope, visible).collect { next ->
                if (generation == attempt) {
                    if (next is MachinePairingState.Waiting || next == MachinePairingState.Connected) keepGuide = true
                    state = next
                }
            }
        }
    }

    fun dismiss() {
        attempt++
        request?.cancel()
        request = null
        keepGuide = false
        state = MachinePairingState.Fallback
    }

    fun close(): Job? {
        closed = true
        val retiring = request
        dismiss()
        return retiring
    }
}
