package app.lody.android.create

import app.lody.android.chat.PendingAttachment
import app.lody.android.runtime.RuntimeScope

/**
 * A new chat whose attachments could not be uploaded after its page was closed. The next plain
 * new-chat page of the same account and workspace takes it back. Memory only: picked attachments
 * are grants of this process, and an encrypted workspace's text never reaches the disk.
 */
internal object HeldCreations {
    class Held(val prompt: String, val attachments: List<PendingAttachment>)

    private val held = mutableMapOf<RuntimeScope, Held>()

    fun keep(scope: RuntimeScope, value: Held) { held[scope] = value }
    fun take(scope: RuntimeScope): Held? = held.remove(scope)
}
