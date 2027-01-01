package app.lody.android.chat

import app.lody.android.runtime.MessageQuoteCard
import app.lody.android.runtime.SessionSnapshot

/**
 * What a conversation's page held when another was opened over it, so returning draws the same
 * place with the same draft at once instead of loading from the tail.
 */
class RetainedConversation internal constructor(
    val id: String,
    internal val prompt: String,
    internal val quotes: List<MessageQuoteCard>,
    internal val attachments: List<PendingAttachment>,
    internal val entries: List<ChatEntry>,
    internal val snapshot: SessionSnapshot?,
    internal val place: TranscriptPlace?,
    /** Folds the reader had opened, which the place may sit inside. */
    internal val disclosures: Map<String, Boolean>,
)

/** A row and where its top edge sat above the bottom content edge. */
internal data class TranscriptPlace(val anchor: BottomAnchoredRowAnchor)

/** Hands a transcript the place to open at, and reads back where the reader is (null at the tail). */
internal class TranscriptPlaceKeeper(initial: TranscriptPlace?, var disclosures: Map<String, Boolean> = emptyMap()) {
    /** Waits until its row is listed; a drag, a send or a jump drops it. */
    var pending: TranscriptPlace? = initial

    /** Whether the requests already waiting on return still have to leave the place alone. */
    var holdsPermissionJump: Boolean = initial != null

    var current: () -> TranscriptPlace? = { null }

    fun read(): TranscriptPlace? = pending ?: current()
}
