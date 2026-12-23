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

    fun route(
        selectedId: String?,
        e2eeFlowOpen: Boolean,
        creatingSession: Boolean,
        creatingWorkspace: Boolean,
    ): String = when {
        e2eeFlowOpen -> E2EE_FLOW
        selectedId != null -> selectedId
        creatingSession -> CREATE
        creatingWorkspace -> CREATE_WORKSPACE
        else -> HOME
    }

    /** The page a back gesture reveals: an E2EE flow goes back to the open chat (or Home), everything else to Home. */
    fun backTarget(route: String, selectedId: String?): String? = when (route) {
        HOME -> null
        E2EE_FLOW -> selectedId ?: HOME
        else -> HOME
    }

    /** Leaving a page for the page under it animates as a pop. */
    fun isPop(from: String, to: String): Boolean = to == HOME || from == E2EE_FLOW
}
