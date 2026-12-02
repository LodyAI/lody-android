package app.lody.android.runtime

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GrantLifetimeTest {
    @Test fun receiptAgeReducesLifetimeAndExpiredGrantCannotBeDelivered() {
        val grant = ShortLivedGrant("fixture", "https://streams.example.org", 60, receivedAtNanos = 0)
        assertEquals(25, grant.remainingSeconds(35_000_000_000))
        assertEquals(0, grant.remainingSeconds(61_000_000_000))
        assertFalse(grant.toString().contains("fixture"))
    }

    @Test fun entitlementWarmPreloadsAndCoalescesConcurrentReadsUntilExpiryOrClear() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var now = 0L
        var fetches = 0
        var gate = CompletableDeferred<JSONObject?>()
        val cache = EntitlementCache(
            fetch = {
                fetches++
                gate.await()
            },
            dispatcher = dispatcher,
            nowNanos = { now },
            ttlNanos = 60_000_000_000L,
        )

        cache.warm(backgroundScope)
        runCurrent()
        assertEquals(1, fetches)

        val concurrentRead = async(dispatcher) { cache.get(backgroundScope) }
        runCurrent()
        assertEquals(1, fetches)

        gate.complete(JSONObject().put("effectivePlanTier", "plus").put("checkoutPending", false))
        val first = concurrentRead.await()
        assertEquals("plus", first?.getString("effectivePlanTier"))
        // Mutating a returned copy must not corrupt the cached projection.
        first?.put("effectivePlanTier", "mutated")

        val cached = cache.get(backgroundScope)
        assertEquals(1, fetches)
        assertEquals("plus", cached?.getString("effectivePlanTier"))

        now = 60_000_000_000L
        gate = CompletableDeferred(JSONObject().put("effectivePlanTier", "free").put("checkoutPending", false))
        val refreshed = cache.get(backgroundScope)
        assertEquals(2, fetches)
        assertEquals("free", refreshed?.getString("effectivePlanTier"))

        cache.clear()
        gate = CompletableDeferred(JSONObject().put("effectivePlanTier", "enterprise").put("checkoutPending", false))
        val afterClear = cache.get(backgroundScope)
        assertEquals(3, fetches)
        assertEquals("enterprise", afterClear?.getString("effectivePlanTier"))
    }
}
