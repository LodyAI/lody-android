package app.lody.android.home

import app.lody.android.cloud.MachinePairingState
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test

class HomeOnboardingPairingTest {
    @Test fun lateResponseCannotRestoreADismissedOrReplacedCommand() = runTest {
        val pairing = HomeOnboardingPairing()
        val oldAttempt = pairing.attempt
        val lateResponse = MachinePairingState.Waiting("old command", 10_000)

        pairing.dismiss()
        pairing.observe(oldAttempt, flowOf(lateResponse))
        assertSame(MachinePairingState.Fallback, pairing.state)
        assertFalse(pairing.keepGuide)

        pairing.generate()
        pairing.observe(oldAttempt, flowOf(lateResponse))
        assertSame(MachinePairingState.Loading, pairing.state)
        assertFalse(pairing.keepGuide)
    }
}
