package app.lody.android.home

import app.lody.android.auth.Account
import app.lody.android.auth.AuthState
import app.lody.android.auth.Workspace
import app.lody.android.auth.WorkspaceContentMode
import app.lody.android.catalog.CatalogState
import app.lody.android.cloud.MachinePairingState
import app.lody.android.runtime.RuntimeScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeOnboardingPairingTest {
    @Test fun switchingAccountsWorkspacesOrModesRetiresTheOldRequestEvenWithTheGuideClosed() = runTest {
        val first = Workspace("one", "First", contentMode = WorkspaceContentMode.PLAINTEXT)
        val second = first.copy(id = "two")
        val user = Account("a", "First user", listOf(first, second))
        val auth = MutableStateFlow(AuthState(account = user, verified = true))
        val catalog = MutableStateFlow(CatalogState(workspace = first))
        val retired = mutableListOf<RuntimeScope>()
        val owner = HomeMachinePairingOwner(backgroundScope, auth, catalog) { scope, _ ->
            flow {
                try {
                    emit(MachinePairingState.Waiting("command", 10_000))
                    awaitCancellation()
                } finally {
                    retired += scope
                }
            }
        }

        fun startAndLeave(): HomeOnboardingPairing {
            runCurrent()
            val pairing = requireNotNull(owner.current)
            pairing.enterGuide()
            runCurrent()
            pairing.leaveGuide()
            return pairing
        }

        val previous = startAndLeave()
        auth.value = auth.value.copy(account = user.copy(id = "b"))
        val replacement = startAndLeave()
        assertEquals(listOf(RuntimeScope("a", "one")), retired)
        assertSame(MachinePairingState.Fallback, previous.state)
        previous.generate()
        assertFalse(previous.keepGuide)
        assertEquals(RuntimeScope("b", "one"), replacement.scope)

        catalog.value = CatalogState(workspace = second)
        startAndLeave()
        auth.value = auth.value.copy(account = user.copy(id = "b", workspaces = listOf(first, second.copy(contentMode = WorkspaceContentMode.E2EE))))
        runCurrent()
        assertNull(owner.current)
        assertEquals(listOf(RuntimeScope("a", "one"), RuntimeScope("b", "one"), RuntimeScope("b", "two")), retired)

        catalog.value = CatalogState(workspace = first)
        startAndLeave()
        auth.value = AuthState()
        runCurrent()
        assertNull(owner.current)
        assertEquals(RuntimeScope("b", "one"), retired.last())
    }
}
