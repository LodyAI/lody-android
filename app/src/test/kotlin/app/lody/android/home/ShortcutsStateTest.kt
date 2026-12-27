package app.lody.android.home

import app.lody.android.runtime.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ShortcutsStateTest {
    private val scope = RuntimeScope("account-shortcuts", "workspace-shortcuts")
    private fun entry(id: String, name: String) = ShortcutEntry(id, scope.accountId, name, null, id, true, raw = """{"id":"$id","name":"$name"}""")

    /** The editor has closed, so a second shortcut can be saved while the first still waits. */
    @Test fun aRefusedSaveTakesBackOnlyItsOwnEntry() = runTest {
        val stored = mutableListOf(entry("a", "Alpha"), entry("b", "Beta"))
        val refuse = CompletableDeferred<Unit>()
        val service = object : ShortcutSettingsService {
            override suspend fun perform(scope: RuntimeScope, action: ShortcutSettingsAction): ShortcutSettingsResult = when (action) {
                ShortcutSettingsAction.List -> ShortcutSettingsResult.Listed(stored.toList())
                is ShortcutSettingsAction.Save -> {
                    if (action.id == "a") {
                        refuse.await()
                        throw RuntimeException(RuntimeFault("shortcut_conflict", RuntimeErrorCategory.BUSINESS))
                    }
                    stored[1] = entry("b", "Beta 2")
                    ShortcutSettingsResult.Listed(stored.toList())
                }
                else -> error("unexpected action")
            }
        }
        val state = ShortcutsState(service, scope)
        state.refresh()

        val first = async { state.save(ShortcutSettingsAction.Save("a", "{}"), entry("a", "Alpha 2")) }
        runCurrent()
        assertEquals(listOf("Alpha 2", "Beta"), state.entries?.map { it.name })

        assertNull(state.save(ShortcutSettingsAction.Save("b", "{}"), entry("b", "Beta 2")))
        refuse.complete(Unit)
        assertEquals("shortcut_conflict", first.await())
        assertEquals(listOf("Alpha", "Beta 2"), state.entries?.map { it.name })
    }
}
