package app.lody.android.runtime

import org.junit.Assert.*
import org.junit.Test

class CreationModelsTest {
    private fun request(text: String, displayText: String? = null, title: String? = null) =
        CreateRequest("s", "t", null, "m", "a", text, null, false, null, null, null, displayText = displayText, title = title)

    @Test fun theOptimisticTitleIsTheShownPromptsFirstLine() {
        assertEquals("First line", request("tokens", displayText = "First line\nsecond line").optimisticTitle)
        assertEquals("Second", request("tokens", displayText = "\n \n Second \nthird").optimisticTitle)
    }

    @Test fun theOptimisticTitleTruncatesAtTwentyFourUnicodeScalars() {
        assertEquals("x".repeat(24) + "…", request("x".repeat(30)).optimisticTitle)
        // Supplementary characters count as one scalar, not two UTF-16 units.
        assertEquals("😀".repeat(24) + "…", request("😀".repeat(30)).optimisticTitle)
        assertEquals("😀".repeat(24), request("😀".repeat(24)).optimisticTitle)
    }

    @Test fun theOptimisticTitleFallsBackToTheDraftTitleWhenNothingWasShown() {
        assertEquals("New session", request("", displayText = "", title = "New session").optimisticTitle)
        assertEquals("New session", request("   ", displayText = "   ", title = "New session").optimisticTitle)
    }
}
