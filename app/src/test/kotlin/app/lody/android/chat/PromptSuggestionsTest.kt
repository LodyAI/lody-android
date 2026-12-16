package app.lody.android.chat

import app.lody.android.runtime.PromptSuggestionEntry
import app.lody.android.runtime.PromptSuggestionText
import app.lody.android.runtime.RuntimeEvent
import app.lody.android.runtime.RuntimeProtocol
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PromptSuggestionsTest {
    private val wsA = RuntimeScope("account-a", "ws-a")
    private val wsB = RuntimeScope("account-a", "ws-b")
    private val leaseA1 = PromptSuggestionLease(wsA, generation = 1)
    private val leaseB1 = PromptSuggestionLease(wsB, generation = 1)

    private fun entry(machineId: String, sessionId: String, text: String): PromptSuggestionEntry =
        requireNotNull(PromptSuggestionEntry.parse(machineId, sessionId, text))

    @Test
    fun protocolDecodesPromptSuggestionsEnforcesBoundsAndCapsAt512() {
        val overId = "a".repeat(PromptSuggestionEntry.MAX_ID_LENGTH + 1)
        val overText = "x".repeat(PromptSuggestionText.MAX_LENGTH + 1)
        val payload = JSONObject()
            .put("type", "promptSuggestions")
            .put(
                "suggestions",
                JSONArray()
                    .put(JSONObject().put("machineId", "m1").put("sessionId", "s1").put("text", "Run tests"))
                    .put(JSONObject().put("machineId", "").put("sessionId", "s2").put("text", "Missing machine"))
                    .put(JSONObject().put("machineId", overId).put("sessionId", "s3").put("text", "Over-length machine"))
                    .put(JSONObject().put("machineId", "m1").put("sessionId", overId).put("text", "Over-length session"))
                    .put(JSONObject().put("machineId", "m1").put("sessionId", "s4").put("text", "   "))
                    .put(JSONObject().put("machineId", "m1").put("sessionId", "s5").put("text", overText))
                    .put("not-an-object")
                    .put(JSONObject().put("machineId", "m2").put("sessionId", "s6").put("text", "Check lint")),
            )

        val event = RuntimeProtocol.event(payload) as RuntimeEvent.PromptSuggestionsUpdated
        assertEquals(
            listOf(
                entry("m1", "s1", "Run tests"),
                entry("m2", "s6", "Check lint"),
            ),
            event.suggestions,
        )

        val oversized = JSONArray()
        for (i in 0 until PromptSuggestionEntry.MAX_ENTRIES + 12) {
            oversized.put(JSONObject().put("machineId", "m1").put("sessionId", "s-$i").put("text", "Next $i"))
        }
        val capped = RuntimeProtocol.event(
            JSONObject().put("type", "promptSuggestions").put("suggestions", oversized),
        ) as RuntimeEvent.PromptSuggestionsUpdated
        assertEquals(PromptSuggestionEntry.MAX_ENTRIES, capped.suggestions.size)
        assertEquals("s-0", capped.suggestions.first().sessionId)
        assertEquals("s-${PromptSuggestionEntry.MAX_ENTRIES - 1}", capped.suggestions.last().sessionId)
    }

    @Test
    fun storeScopesToWorkspacePreservesAnsweredAcrossDisconnectsAndClearsOnLogout() = runTest {
        val store = PromptSuggestionsStore()
        store.applySnapshot(
            leaseA1,
            listOf(
                entry("m1", "s1", "Run tests"),
                entry("m1", "s2", "Review diff"),
            ),
        )
        assertEquals("Run tests", store.observe(wsA, "m1", "s1").first()?.value)
        assertEquals("Review diff", store.observe(wsA, "m1", "s2").first()?.value)
        assertNull(store.observe(wsB, "m1", "s1").first())

        // Sending retires s1's active hint without affecting s2.
        val shown = requireNotNull(store.observe(wsA, "m1", "s1").first())
        store.markAnswered(wsA, "m1", "s1", shown)
        assertNull(store.observe(wsA, "m1", "s1").first())
        assertEquals("Review diff", store.observe(wsA, "m1", "s2").first()?.value)

        // Transient empty snapshot and reconnect with same text keep answered suppression intact.
        store.applySnapshot(leaseA1, emptyList())
        assertNull(store.observe(wsA, "m1", "s1").first())
        store.applySnapshot(leaseA1, listOf(entry("m1", "s1", "Run tests")))
        assertNull(store.observe(wsA, "m1", "s1").first())

        // A genuinely different non-blank suggestion clears suppression.
        store.applySnapshot(leaseA1, listOf(entry("m1", "s1", "Push branch")))
        assertEquals("Push branch", store.observe(wsA, "m1", "s1").first()?.value)

        // Logout clears answered history too.
        val pushed = requireNotNull(store.observe(wsA, "m1", "s1").first())
        store.markAnswered(wsA, "m1", "s1", pushed)
        store.clear()
        store.applySnapshot(leaseA1, listOf(entry("m1", "s1", "Push branch")))
        assertEquals("Push branch", store.observe(wsA, "m1", "s1").first()?.value)
    }

    @Test
    fun leaseTrackingPreventsDelayedStateCollectorFromClobberingFreshSnapshot() = runTest {
        val store = PromptSuggestionsStore()
        store.applySnapshot(leaseA1, listOf(entry("m1", "s1", "Old workspace hint")))
        assertEquals("Old workspace hint", store.observe(wsA, "m1", "s1").first()?.value)

        // Event for wsB arrives before owner.state collector delivers leaseB1: delayed onLeaseChanged(leaseB1) must not wipe it.
        store.applySnapshot(leaseB1, listOf(entry("m1", "s1", "Fresh wsB hint")))
        store.onLeaseChanged(leaseB1)
        assertNull(store.observe(wsA, "m1", "s1").first())
        assertEquals("Fresh wsB hint", store.observe(wsB, "m1", "s1").first()?.value)

        // Moving to a new generation or stopping clears latest while keeping answered marks.
        val shown = requireNotNull(store.observe(wsB, "m1", "s1").first())
        store.markAnswered(wsB, "m1", "s1", shown)
        store.onLeaseChanged(null)
        assertNull(store.observe(wsB, "m1", "s1").first())
        store.applySnapshot(PromptSuggestionLease(wsB, generation = 2), listOf(entry("m1", "s1", "Fresh wsB hint")))
        assertNull(store.observe(wsB, "m1", "s1").first())
    }
}
