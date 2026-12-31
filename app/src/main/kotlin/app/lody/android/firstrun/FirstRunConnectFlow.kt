package app.lody.android.firstrun

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** What the connect page needs to know about the selected workspace. */
internal data class FirstRunCatalog(
    /** Account and workspace; null when the selection is not a verified plaintext workspace. */
    val key: String?,
    /** The catalog is live, not restored from the cache or still loading. */
    val synced: Boolean,
    val hasMachines: Boolean,
    val hasChats: Boolean,
    /** The first computer that is both registered in the workspace and online. */
    val onlineMachineId: String?,
    /** Presence was read, so no [onlineMachineId] means that no computer is online. */
    val presenceKnown: Boolean = true,
)

/**
 * When Home shows the connect page, and what follows once a computer is online. The page opens by
 * itself until "Later", then only from the guide on Chats (iOS `FirstRunConnectFlow`).
 */
internal class FirstRunConnectFlow(
    private val readLater: (String) -> Boolean,
    private val writeLater: (String) -> Unit,
) {
    private var catalog by mutableStateOf<FirstRunCatalog?>(null)
    private var later by mutableStateOf(false)
    /** This workspace was seen without a computer, so its first one is worth announcing. */
    private var waiting by mutableStateOf(false)
    /** The page opened for a workspace just created here, before its first sync confirmed it is empty. */
    private var assumedEmpty = false
    /** Reported by the open page, which keeps its word even if the computer goes offline again. */
    private var reported by mutableStateOf<String?>(null)
    var pageOpen by mutableStateOf(false)
        private set

    val showsGuide: Boolean
        get() = waiting && later && catalog?.let { !it.hasMachines && !it.hasChats } == true

    /** The computer the page reports, and hands over to New Session while it is open. */
    val connectedMachineId: String? get() = reported ?: catalog?.onlineMachineId

    /** Opens the page for a workspace the user just created: it is empty, so there is no sync to wait for. */
    fun created(key: String) {
        catalog = FirstRunCatalog(key, synced = false, hasMachines = false, hasChats = false, onlineMachineId = null)
        later = false
        waiting = true
        reported = null
        assumedEmpty = true
        pageOpen = true
    }

    /**
     * Applies the latest catalog. [uncovered] is false while another page is over Chats or the app is
     * in the background, which delays the page but never closes it. Returns a computer to announce.
     */
    fun update(next: FirstRunCatalog, uncovered: Boolean): String? {
        if (next.key != catalog?.key) {
            later = next.key?.let(readLater) == true
            waiting = false
            pageOpen = false
            reported = null
            assumedEmpty = false
        }
        catalog = next
        if (assumedEmpty && next.synced) {
            val hasOnlyOfflineMachines = next.hasMachines && next.onlineMachineId == null
            if (hasOnlyOfflineMachines && next.presenceKnown) {
                pageOpen = false
                waiting = false
            }
            assumedEmpty = hasOnlyOfflineMachines && !next.presenceKnown
        }
        if (!next.hasMachines) reported = null
        when {
            next.key == null -> Unit
            !next.hasMachines && !next.hasChats -> if (next.synced) {
                waiting = true
                if (!later && uncovered) pageOpen = true
            }
            // A chat was started from a page above this one, so there is no first session to offer.
            pageOpen && next.hasChats -> finish()
            pageOpen -> if (uncovered && reported == null) reported = next.onlineMachineId
            waiting && next.onlineMachineId != null -> {
                waiting = false
                return next.onlineMachineId
            }
        }
        return null
    }

    fun open() { pageOpen = waiting }

    fun later() {
        remember()
        pageOpen = false
        reported = null
    }

    /** The page is done: New Session, or a chat that already started, takes over. */
    fun finish() {
        later()
        waiting = false
    }

    private fun remember() {
        later = true
        catalog?.key?.let(writeLater)
    }
}
