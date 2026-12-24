package app.lody.android.runtime

import org.junit.Assert.*
import org.junit.Test

class RuntimeHealthTest {
    @Test fun startupAndHeartbeatHaveDifferentDeadlines() {
        val health = RuntimeHealth()
        health.started(100)
        assertFalse(health.timedOut(20_099))
        assertTrue(health.timedOut(20_100))
        health.acknowledged(21_000)
        assertFalse(health.timedOut(28_999))
        assertTrue(health.timedOut(29_000))
    }

    @Test fun backgroundTimeDoesNotConsumeHeartbeatBudget() {
        val health = RuntimeHealth()
        health.started(0)
        health.acknowledged(1)
        health.suspend(1)
        assertFalse(health.timedOut(600_000))
        health.resume(600_000)
        assertFalse(health.timedOut(607_999))
        assertTrue(health.timedOut(608_000))
    }

    @Test fun automaticRecoveryIsBoundedAndWindowExpires() {
        val health = RuntimeHealth()
        assertTrue(health.allowRestart(0))
        assertTrue(health.allowRestart(1))
        assertTrue(health.allowRestart(2))
        assertFalse(health.allowRestart(3))
        assertTrue(health.allowRestart(60_000))
        assertFalse(health.allowRestart(60_000))
        health.resetRestarts()
        assertTrue(health.allowRestart(60_001))
    }

    @Test fun needsPingSkipsRecentTrafficAndResumesAfterInterval() {
        val health = RuntimeHealth()
        health.started(0)
        assertFalse(health.needsPing(5_000))
        health.acknowledged(1_000)
        assertFalse(health.needsPing(4_999))
        assertTrue(health.needsPing(5_000))
        // Any incoming traffic resets the ping window.
        health.acknowledged(4_500)
        assertFalse(health.needsPing(8_499))
        assertTrue(health.needsPing(8_500))
        health.suspend(8_500)
        assertFalse(health.needsPing(100_000))
    }

    @Test fun perStreamBootstrapIsBoundedNonSlidingAndRestoresHeartbeatOnCompletion() {
        val health = RuntimeHealth()
        health.started(0)
        health.acknowledged(1_000)
        health.beginBootstrap("meta", 1_000, budgetMs = 30_000)

        // Cold WASM import may block JS longer than the 8 s steady-state heartbeat.
        assertFalse(health.timedOut(20_000))
        // Repeated beginBootstrap on the same active stream must not slide its expiry.
        health.beginBootstrap("meta", 25_000, budgetMs = 30_000)
        assertFalse(health.timedOut(30_999))
        assertTrue(health.timedOut(31_000))

        // Completing one stream keeps another active stream's grace intact until it finishes.
        health.acknowledged(10_000)
        health.beginBootstrap("machine", 15_000, budgetMs = 40_000)
        health.endBootstrap("meta")
        assertFalse(health.timedOut(40_000))
        health.acknowledged(45_000)
        health.endBootstrap("machine")
        assertFalse(health.timedOut(52_999))
        assertTrue(health.timedOut(53_000))
    }

    @Test fun bootstrapGraceShiftsAcrossSuspensionAndResetsOnRestartWhileActive() {
        val health = RuntimeHealth()
        health.started(0)
        health.acknowledged(1_000)
        health.beginBootstrap("meta", 1_000, budgetMs = 30_000)
        health.suspend(5_000)
        assertFalse(health.timedOut(100_000))
        health.resume(105_000)
        // 26 s of the 30 s grace window remain after 100 s in background.
        assertFalse(health.timedOut(120_000))
        assertFalse(health.timedOut(130_999))
        assertTrue(health.timedOut(131_000))

        // Restarting the runtime while a bootstrap grace window is still active must clear it.
        health.acknowledged(200_000)
        health.beginBootstrap("meta", 200_000, budgetMs = 90_000)
        assertFalse(health.timedOut(215_000))
        health.started(205_000)
        health.acknowledged(206_000)
        assertFalse(health.timedOut(213_999))
        assertTrue(health.timedOut(214_000))
    }
}
