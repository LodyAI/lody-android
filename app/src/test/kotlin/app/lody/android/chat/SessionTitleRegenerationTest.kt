package app.lody.android.chat

import org.junit.Assert.*
import org.junit.Test

class SessionTitleRegenerationTest {
    @Test
    fun availabilityHandlesArchivedOfflineUnknownAndCapabilities() {
        assertEquals(
            SessionTitleRegeneration.Availability.Archived,
            SessionTitleRegeneration.availability(
                archived = true,
                machineId = "m1",
                machineOnline = true,
                capabilities = mapOf(SessionTitleRegeneration.CAPABILITY to 1),
            ),
        )
        assertEquals(
            SessionTitleRegeneration.Availability.Offline,
            SessionTitleRegeneration.availability(
                archived = false,
                machineId = "m1",
                machineOnline = false,
                capabilities = mapOf(SessionTitleRegeneration.CAPABILITY to 1),
            ),
        )
        assertEquals(
            SessionTitleRegeneration.Availability.Available,
            SessionTitleRegeneration.availability(
                archived = false,
                machineId = "m1",
                machineOnline = null,
                capabilities = mapOf(SessionTitleRegeneration.CAPABILITY to 1),
            ),
        )
        assertEquals(
            SessionTitleRegeneration.Availability.Unsupported,
            SessionTitleRegeneration.availability(
                archived = false,
                machineId = "m1",
                machineOnline = true,
                capabilities = mapOf("messageQuotes" to 1),
            ),
        )
        assertEquals(
            SessionTitleRegeneration.Availability.Unsupported,
            SessionTitleRegeneration.availability(
                archived = false,
                machineId = "",
                machineOnline = true,
                capabilities = mapOf(SessionTitleRegeneration.CAPABILITY to 1),
            ),
        )
    }
}
