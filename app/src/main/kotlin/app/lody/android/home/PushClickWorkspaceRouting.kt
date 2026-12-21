package app.lody.android.home

/**
 * Decides how a pending push click moves Home to its workspace without trapping the user there.
 *
 * Home selects the click's workspace once. If the user then switches to another workspace (after
 * arriving, or while the switch was still in flight), the click is abandoned so a locked or revoked
 * encrypted workspace cannot pull the user back on every later workspace change.
 */
internal object PushClickWorkspaceRouting {
    data class Progress(val requestedFromWorkspaceId: String?, val arrived: Boolean)

    enum class Action { SELECT_TARGET, WAIT, ABANDON, PROCEED }

    data class Step(val action: Action, val progress: Progress?)

    fun step(targetWorkspaceId: String, currentWorkspaceId: String?, progress: Progress?): Step {
        if (currentWorkspaceId == targetWorkspaceId) {
            return Step(Action.PROCEED, Progress(progress?.requestedFromWorkspaceId, arrived = true))
        }
        // Fresh click, or the selection was requested before any workspace was loaded (the user
        // could not have chosen one yet): select the click's workspace.
        if (progress == null || (!progress.arrived && progress.requestedFromWorkspaceId == null)) {
            return Step(Action.SELECT_TARGET, Progress(currentWorkspaceId, arrived = false))
        }
        if (progress.arrived || currentWorkspaceId != progress.requestedFromWorkspaceId) {
            return Step(Action.ABANDON, null)
        }
        return Step(Action.WAIT, progress)
    }
}
