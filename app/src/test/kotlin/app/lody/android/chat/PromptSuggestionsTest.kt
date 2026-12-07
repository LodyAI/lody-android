package app.lody.android.chat

import app.lody.android.runtime.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PromptSuggestionsTest {
    private val wsA = RuntimeScope("account-a", "ws-a")
    private val wsB = RuntimeScope("account-a", "ws-b")

    private class FakeRuntime(override val scope: RuntimeScope) : CloudRuntime {
        val mutableState = MutableStateFlow(RuntimeStatus())
        override val state: StateFlow<RuntimeStatus> = mutableState
        val mutableEvents = MutableSharedFlow<RuntimeEmission>(extraBufferCapacity = 16)
        override val events: Flow<RuntimeEmission> = mutableEvents
        override suspend fun start() {
            mutableState.value = RuntimeStatus(phase = RuntimePhase.READY, generation = 1)
        }
        override suspend fun setActive(active: Boolean) = Unit
        override suspend fun execute(command: RuntimeCommand): RuntimeResult = RuntimeResult.Pong(true)
        override suspend fun stop() {
            mutableState.value = RuntimeStatus(phase = RuntimePhase.STOPPED)
        }
    }

    @Test
    fun protocolDecodesPromptSuggestionsAndSkipsMalformedEntries() {
        val payload = JSONObject()
            .put("type", "promptSuggestions")
            .put(
                "suggestions",
                JSONArray()
                    .put(JSONObject().put("machineId", "m1").put("sessionId", "s1").put("text", "Run tests"))
                    .put(JSONObject().put("machineId", "").put("sessionId", "s2").put("text", "Missing machine"))
                    .put(JSONObject().put("machineId", "m1").put("sessionId", "s3").put("text", "   "))
                    .put(JSONObject().put("machineId", "m1").put("sessionId", "s4").put("text", "x".repeat(16_385)))
                    .put("not-an-object")
                    .put(JSONObject().put("machineId", "m2").put("sessionId", "s5").put("text", "Check lint")),
            )

        val event = RuntimeProtocol.event(payload) as RuntimeEvent.PromptSuggestionsUpdated
        assertEquals(
            listOf(
                PromptSuggestionEntry("m1", "s1", "Run tests"),
                PromptSuggestionEntry("m2", "s5", "Check lint"),
            ),
            event.suggestions,
        )
    }

    @Test
    fun answeredSuggestionStaysHiddenAcrossTransientDisconnectUntilReplaced() {
        val key = PromptSuggestionKey("ws-a", "m1", "s1")
        val other = PromptSuggestionKey("ws-a", "m1", "s2")
        var state = PromptSuggestionsState()
            .applySnapshot(
                "ws-a",
                listOf(
                    PromptSuggestionEntry("m1", "s1", "Run tests"),
                    PromptSuggestionEntry("m1", "s2", "Review diff"),
                ),
            )

        assertEquals("Run tests", state.visibleFor(key))
        assertEquals("Review diff", state.visibleFor(other))

        // Sending retires s1's current hint without affecting s2.
        state = state.markAnswered(key, "Run tests")
        assertNull(state.visibleFor(key))
        assertEquals("Review diff", state.visibleFor(other))

        // Transient disconnect / empty snapshot keeps the answered mark intact.
        state = state.applySnapshot("ws-a", emptyList())
        assertNull(state.visibleFor(key))

        // Reconnecting with the same old suggestion keeps it hidden.
        state = state.applySnapshot("ws-a", listOf(PromptSuggestionEntry("m1", "s1", "Run tests")))
        assertNull(state.visibleFor(key))

        // A genuinely different non-blank suggestion clears suppression and appears.
        state = state.applySnapshot("ws-a", listOf(PromptSuggestionEntry("m1", "s1", "Push branch")))
        assertEquals("Push branch", state.visibleFor(key))
    }

    @Test
    fun storeScopesToActiveWorkspaceSurvivesRemountAndClearsOnLogout() = runTest {
        val runtimes = mutableMapOf<RuntimeScope, FakeRuntime>()
        val owner = RuntimeOwner(
            factory = { scope -> FakeRuntime(scope).also { runtimes[scope] = it } },
            dispatcher = StandardTestDispatcher(testScheduler),
        )
        val store = PromptSuggestionsStore(owner, backgroundScope)
        val observed = mutableListOf<String?>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            store.observe(wsA, "m1", "s1").toList(observed)
        }

        owner.activate(wsA)
        runCurrent()
        runtimes.getValue(wsA).mutableEvents.emit(
            RuntimeEmission(
                generation = 1,
                event = RuntimeEvent.PromptSuggestionsUpdated(
                    listOf(PromptSuggestionEntry("m1", "s1", "Fix failing tests")),
                ),
            ),
        )
        runCurrent()
        assertEquals(listOf(null, "Fix failing tests"), observed)

        // Marking answered hides the hint even when the screen remounts (new collector).
        store.markAnswered(wsA, "m1", "s1", "Fix failing tests")
        runCurrent()
        assertEquals(null, observed.last())
        collector.cancel()

        assertNull(store.observe(wsA, "m1", "s1").first())

        // A new suggestion becomes visible again.
        runtimes.getValue(wsA).mutableEvents.emit(
            RuntimeEmission(
                generation = 1,
                event = RuntimeEvent.PromptSuggestionsUpdated(
                    listOf(PromptSuggestionEntry("m1", "s1", "Open pull request")),
                ),
            ),
        )
        runCurrent()
        assertEquals("Open pull request", store.observe(wsA, "m1", "s1").first())

        // Switching workspaces clears active suggestions from the old workspace.
        owner.activate(wsB)
        runCurrent()
        assertNull(store.observe(wsA, "m1", "s1").first())

        // Logout clears answered history too.
        store.markAnswered(wsB, "m1", "s1", "Old")
        store.clear()
        runtimes.getValue(wsB).mutableEvents.emit(
            RuntimeEmission(
                generation = 1,
                event = RuntimeEvent.PromptSuggestionsUpdated(
                    listOf(PromptSuggestionEntry("m1", "s1", "Old")),
                ),
            ),
        )
        runCurrent()
        assertEquals("Old", store.observe(wsB, "m1", "s1").first())

        owner.clear()
    }

    @Test
    fun composerVisibilityMatchesStrictEmptyInteractiveContract() {
        assertEquals(
            "Run tests",
            visiblePromptSuggestion("Run tests", draftText = "", composing = false, active = true, queueEditing = false),
        )
        // Non-empty draft (including whitespace) hides it.
        assertNull(visiblePromptSuggestion("Run tests", draftText = "a", composing = false, active = true, queueEditing = false))
        assertNull(visiblePromptSuggestion("Run tests", draftText = " ", composing = false, active = true, queueEditing = false))
        // IME pre-edit composition hides it.
        assertNull(visiblePromptSuggestion("Run tests", draftText = "", composing = true, active = true, queueEditing = false))
        // Disabled/submitting composer or queue-edit mode hides it.
        assertNull(visiblePromptSuggestion("Run tests", draftText = "", composing = false, active = false, queueEditing = false))
        assertNull(visiblePromptSuggestion("Run tests", draftText = "", composing = false, active = true, queueEditing = true))
        // Null, empty, or blank suggestion hides it.
        assertNull(visiblePromptSuggestion(null, draftText = "", composing = false, active = true, queueEditing = false))
        assertNull(visiblePromptSuggestion("", draftText = "", composing = false, active = true, queueEditing = false))
        assertNull(visiblePromptSuggestion("   \n ", draftText = "", composing = false, active = true, queueEditing = false))
    }
}
