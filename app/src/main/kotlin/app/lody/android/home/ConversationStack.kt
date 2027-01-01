package app.lody.android.home

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import app.lody.android.chat.RetainedConversation

/**
 * The open conversation and the one under it. A Side Chat or related conversation opens over the
 * conversation it was opened from; opening a second replaces the first, so one Back always returns
 * to the covered one, where it was left.
 */
@Stable
internal class ConversationStack(selected: String? = null, covered: String? = null) {
    private var top by mutableStateOf(selected)

    /** The conversation Back returns to, or null when Back leaves for the list. */
    var covered by mutableStateOf(covered)
        private set

    /** The conversation the last return left, so that change animates as a pop. */
    var returnedFrom by mutableStateOf<String?>(null)
        private set

    /** What the covered page held. Memory only: an encrypted workspace's draft never reaches storage. */
    private var retained: RetainedConversation? = null

    /** Selecting anything directly leaves no conversation underneath. */
    var selected: String?
        get() = top
        set(value) {
            if (value == top) return
            val returns = value != null && value == covered
            returnedFrom = if (returns) top else null
            if (!returns) retained = null
            top = value
            covered = null
        }

    fun openOver(id: String) {
        val base = covered ?: top
        if (base == null || id == base) {
            selected = id
            return
        }
        returnedFrom = null
        covered = base
        top = id
    }

    /** Puts [id] under the open conversation, for a Side Chat opened from a link. */
    fun cover(id: String) {
        if (top != null && id != top) covered = id
    }

    fun back() { selected = covered }

    /** Called as a page leaves; only the covered conversation keeps anything. */
    fun retain(conversation: RetainedConversation) {
        if (conversation.id == covered) retained = conversation
    }

    fun retained(id: String): RetainedConversation? = retained?.takeIf { it.id == id }

    /** The returned page owns its state again. */
    fun release(id: String) {
        if (retained?.id == id && covered != id) retained = null
    }

    companion object {
        val Saver = Saver<ConversationStack, List<String?>>(
            save = { arrayListOf(it.selected, it.covered) },
            restore = { ConversationStack(it[0], it[1]) },
        )
    }
}
