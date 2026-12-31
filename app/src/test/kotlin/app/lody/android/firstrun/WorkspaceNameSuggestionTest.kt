package app.lody.android.firstrun

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkspaceNameSuggestionTest {
    @Test fun nameComesFromTheCompanyThenThePerson() {
        val maya = "Maya Chen"
        val cases = listOf(
            Triple("maya@acme.dev", maya, "Acme"),
            Triple("maya@mail.acme.co.uk", maya, "Acme"),
            Triple("maya@blue-sky.com", maya, "Blue Sky"),
            Triple("maya@gmail.com", maya, "Maya’s workspace"),
            Triple("maya@yahoo.co.jp", maya, "Maya’s workspace"),
            Triple("x7f2@privaterelay.appleid.com", maya, "Maya’s workspace"),
            Triple("1+maya@users.noreply.github.com", maya, "Maya’s workspace"),
            Triple("maya@gmail.com", "maya@gmail.com", "My Workspace"),
            Triple("maya@gmail.com", " ", "My Workspace"),
            Triple("", "", "My Workspace"),
        )
        for ((email, name, expected) in cases) {
            assertEquals(email, expected, WorkspaceNameSuggestion.make(email, name, "My Workspace") { "$it’s workspace" })
        }
    }
}
