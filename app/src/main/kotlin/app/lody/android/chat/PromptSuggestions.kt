package app.lody.android.chat

import app.lody.android.runtime.PromptSuggestionEntry
import app.lody.android.runtime.RuntimeEvent
import app.lody.android.runtime.RuntimeOwner
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Key scoping one session's prompt suggestion and answered-suppression state. */
data class PromptSuggestionKey(
    val workspaceId: String,
    val machineId: String,
    val sessionId: String,
)

/**
 * Pure state machine matching web `use-session-prompt-suggestion.ts`:
 * - Tracks the latest non-blank upstream suggestion per `(workspaceId, machineId, sessionId)`.
 * - Remembers the suggestion text that was active when the user sent a turn so the same old hint
 *   does not flash back into the cleared composer while the agent works on the new turn.
 * - Transient nulls/disconnects keep the answered mark intact; only a different non-blank
 *   upstream suggestion clears it.
 */
internal data class PromptSuggestionsState(
    val latest: Map<PromptSuggestionKey, String> = emptyMap(),
    val answered: Map<PromptSuggestionKey, String> = emptyMap(),
) {
    fun visibleFor(key: PromptSuggestionKey): String? {
        val raw = latest[key]?.takeIf { it.isNotBlank() } ?: return null
        return if (answered[key] == raw) null else raw
    }

    fun applySnapshot(workspaceId: String, entries: List<PromptSuggestionEntry>): PromptSuggestionsState {
        val nextLatest = buildMap(entries.size) {
            for (entry in entries) {
                if (entry.machineId.isNotBlank() && entry.sessionId.isNotBlank() && entry.text.isNotBlank()) {
                    put(PromptSuggestionKey(workspaceId, entry.machineId, entry.sessionId), entry.text)
                }
            }
        }
        val nextAnswered = if (answered.isEmpty()) {
            answered
        } else {
            answered.filter { (key, answeredText) ->
                if (key.workspaceId != workspaceId) true
                else {
                    val upstream = nextLatest[key]
                    // Transient null/empty keeps suppression; only a different non-blank text clears it.
                    upstream == null || upstream == answeredText
                }
            }
        }
        return copy(latest = nextLatest, answered = nextAnswered)
    }

    fun clearLatest(): PromptSuggestionsState =
        if (latest.isEmpty()) this else copy(latest = emptyMap())

    fun markAnswered(key: PromptSuggestionKey, text: String): PromptSuggestionsState {
        if (text.isBlank()) return this
        if (answered[key] == text) return this
        return copy(answered = answered + (key to text))
    }
}

/**
 * Visibility rule matching web `ChatComposer` prompt suggestion contract:
 * show only when the composer is interactive, not editing a queued item, strictly empty,
 * not mid-IME composition, and the suggestion is non-blank.
 */
internal fun visiblePromptSuggestion(
    suggestion: String?,
    draftText: String,
    composing: Boolean,
    active: Boolean,
    queueEditing: Boolean,
): String? {
    if (!active || queueEditing || draftText.isNotEmpty() || composing) return null
    return suggestion?.takeIf { it.isNotBlank() }
}

/**
 * App-scoped in-memory holder for workspace prompt suggestions and per-session answered suppression.
 * Survives conversation remounts and tab switches; cleared on logout.
 */
class PromptSuggestionsStore(
    owner: RuntimeOwner,
    scope: CoroutineScope,
) {
    private val state = MutableStateFlow(PromptSuggestionsState())

    init {
        scope.launch {
            owner.state
                .map { it.scope to it.status.generation }
                .distinctUntilChanged()
                .collect {
                    state.value = state.value.clearLatest()
                }
        }
        scope.launch {
            owner.events.collect { emission ->
                val event = emission.event as? RuntimeEvent.PromptSuggestionsUpdated ?: return@collect
                val owned = owner.state.value
                if (emission.scope != owned.scope || emission.generation != owned.status.generation) return@collect
                state.value = state.value.applySnapshot(emission.scope.workspaceId, event.suggestions)
            }
        }
    }

    /** Latest visible (non-answered) prompt suggestion for one conversation, or null. */
    fun observe(scope: RuntimeScope, machineId: String, sessionId: String): Flow<String?> {
        val key = PromptSuggestionKey(scope.workspaceId, machineId, sessionId)
        return state.map { it.visibleFor(key) }.distinctUntilChanged()
    }

    /** Retires [text] for this conversation after an accepted send until a different suggestion arrives. */
    fun markAnswered(scope: RuntimeScope, machineId: String, sessionId: String, text: String) {
        val key = PromptSuggestionKey(scope.workspaceId, machineId, sessionId)
        state.value = state.value.markAnswered(key, text)
    }

    /** Clears all cached suggestions and answered marks (called on logout). */
    fun clear() {
        state.value = PromptSuggestionsState()
    }
}
