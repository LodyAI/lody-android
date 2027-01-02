package app.lody.android.home

/**
 * Compact (phone) navigation routes over Home. An E2EE flow (an invite or pairing link that just
 * arrived) outranks an open chat: otherwise a link tapped while a chat is open lands back on that
 * chat and the flow stays hidden. Closing the flow returns to the chat still open underneath.
 */
internal object CompactSessionRoute {
    const val HOME = "home"
    const val E2EE_FLOW = "e2ee-flow"
    const val CREATE = "create"
    const val CREATE_WORKSPACE = "create-workspace"
    /** First run: waiting for the first computer. It stands in for Home, so any other page may cover it. */
    const val CONNECT = "connect"

    fun route(
        selectedId: String?,
        e2eeFlowOpen: Boolean,
        creatingSession: Boolean,
        creatingWorkspace: Boolean,
        connecting: Boolean = false,
    ): String = when {
        e2eeFlowOpen -> E2EE_FLOW
        selectedId != null -> selectedId
        creatingSession -> CREATE
        creatingWorkspace -> CREATE_WORKSPACE
        connecting -> CONNECT
        else -> HOME
    }

    /**
     * The page a back gesture reveals: an E2EE flow goes back to the open chat (or Home), a chat opened
     * over another to that chat ([coveredId]), everything else to Home or the page standing in for it.
     */
    fun backTarget(route: String, selectedId: String?, connecting: Boolean = false, coveredId: String? = null): String? {
        val root = if (connecting) CONNECT else HOME
        return when (route) {
            HOME, CONNECT -> null
            E2EE_FLOW -> selectedId ?: root
            selectedId -> coveredId ?: root
            else -> root
        }
    }

    /** Leaving a page for the page under it animates as a pop. */
    fun isPop(from: String, to: String, returnedFrom: String? = null): Boolean = to == HOME || from == returnedFrom || from == E2EE_FLOW || to == CONNECT && from != HOME
}
