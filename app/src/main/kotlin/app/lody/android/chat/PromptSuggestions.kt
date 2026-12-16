package app.lody.android.chat

import app.lody.android.runtime.PromptSuggestionEntry
import app.lody.android.runtime.PromptSuggestionText
import app.lody.android.runtime.RuntimeEvent
import app.lody.android.runtime.RuntimeOwner
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Validated key scoping one session's advisory prompt suggestion and answered suppression. */
@ConsistentCopyVisibility
data class PromptSuggestionKey private constructor(
    val workspaceId: String,
    val machineId: String,
    val sessionId: String,
) {
    companion object {
        fun of(workspaceId: String, machineId: String, sessionId: String): PromptSuggestionKey? {
            if (workspaceId.isBlank()) return null
            if (machineId.isBlank() || machineId.length > PromptSuggestionEntry.MAX_ID_LENGTH) return null
            if (sessionId.isBlank() || sessionId.length > PromptSuggestionEntry.MAX_ID_LENGTH) return null
            return PromptSuggestionKey(workspaceId, machineId, sessionId)
        }
    }
}

/** Identifies one active runtime lease `(scope, generation)` for atomic snapshot fencing. */
internal data class PromptSuggestionLease(
    val scope: RuntimeScope,
    val generation: Long,
)

/**
 * App-scoped in-memory store for workspace prompt suggestions and per-session answered marks.
 *
 * Invariants (matching web `use-session-prompt-suggestion.ts`):
 * - Keeps the latest valid non-blank upstream suggestion per `(workspaceId, machineId, sessionId)`.
 * - Retires the active suggestion text on accepted send so the old hint does not reappear in the
 *   emptied composer while the agent works on the new turn.
 * - Transient disconnects, empty snapshots, and runtime lease switches preserve answered marks;
 *   only a different non-blank upstream suggestion or [clear] (logout) clears them.
 * - All mutations use atomic [MutableStateFlow.update] and track [PromptSuggestionLease] so an
 *   event arriving before the state collector cannot be clobbered by a delayed lease notification.
 */
class PromptSuggestionsStore {
    private data class Snapshot(
        val lease: PromptSuggestionLease? = null,
        val latest: Map<PromptSuggestionKey, PromptSuggestionText> = emptyMap(),
        val answered: Map<PromptSuggestionKey, PromptSuggestionText> = emptyMap(),
    ) {
        fun visibleFor(key: PromptSuggestionKey): PromptSuggestionText? {
            val raw = latest[key] ?: return null
            return if (answered[key] == raw) null else raw
        }
    }

    private val state = MutableStateFlow(Snapshot())

    /** Connects this store to [owner]'s lifecycle and events for the app lifetime. */
    fun attach(owner: RuntimeOwner, scope: CoroutineScope) {
        scope.launch {
            owner.state
                .map { owned -> owned.scope?.let { PromptSuggestionLease(it, owned.status.generation) } }
                .distinctUntilChanged()
                .collect(::onLeaseChanged)
        }
        scope.launch {
            owner.events.collect { emission ->
                val event = emission.event as? RuntimeEvent.PromptSuggestionsUpdated ?: return@collect
                val owned = owner.state.value
                val expected = owned.scope?.let { PromptSuggestionLease(it, owned.status.generation) } ?: return@collect
                if (emission.scope != expected.scope || emission.generation != expected.generation) return@collect
                applySnapshot(expected, event.suggestions)
            }
        }
    }

    internal fun onLeaseChanged(lease: PromptSuggestionLease?) {
        state.update { current ->
            if (current.lease == lease) current
            else current.copy(lease = lease, latest = emptyMap())
        }
    }

    internal fun applySnapshot(lease: PromptSuggestionLease, entries: List<PromptSuggestionEntry>) {
        val workspaceId = lease.scope.workspaceId
        val nextLatest = buildMap(minOf(entries.size, PromptSuggestionEntry.MAX_ENTRIES)) {
            for (entry in entries.take(PromptSuggestionEntry.MAX_ENTRIES)) {
                val key = PromptSuggestionKey.of(workspaceId, entry.machineId, entry.sessionId) ?: continue
                put(key, entry.text)
            }
        }
        state.update { current ->
            val nextAnswered = if (current.answered.isEmpty()) {
                current.answered
            } else {
                current.answered.filter { (key, answeredText) ->
                    if (key.workspaceId != workspaceId) true
                    else {
                        val upstream = nextLatest[key]
                        // Transient null/empty keeps suppression; only a different non-blank text clears it.
                        upstream == null || upstream == answeredText
                    }
                }
            }
            Snapshot(lease = lease, latest = nextLatest, answered = nextAnswered)
        }
    }

    /** Latest visible (non-answered) prompt suggestion for one conversation, or null. */
    fun observe(scope: RuntimeScope, machineId: String, sessionId: String): Flow<PromptSuggestionText?> {
        val key = PromptSuggestionKey.of(scope.workspaceId, machineId, sessionId) ?: return flowOf(null)
        return state.map { it.visibleFor(key) }.distinctUntilChanged()
    }

    /** Retires [text] for this conversation after an accepted send until a different suggestion arrives. */
    fun markAnswered(scope: RuntimeScope, machineId: String, sessionId: String, text: PromptSuggestionText) {
        val key = PromptSuggestionKey.of(scope.workspaceId, machineId, sessionId) ?: return
        state.update { current ->
            if (current.answered[key] == text) current
            else current.copy(answered = current.answered + (key to text))
        }
    }

    /** Clears all cached suggestions and answered marks (called on logout). */
    fun clear() {
        state.value = Snapshot()
    }
}
