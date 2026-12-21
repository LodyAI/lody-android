package app.lody.android.auth

import app.lody.android.runtime.RuntimeScope
import app.lody.android.runtime.ShortLivedGrant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class StreamsGrantCacheTest {
    private class MemoryStore(var saved: Credential? = null) : CredentialStore {
        var clears = 0
        var failRead = false
        override suspend fun read(): Credential? {
            if (failRead) throw AuthFailure("credentials_unavailable")
            return saved
        }
        override suspend fun write(credential: Credential) {
            saved = credential
        }
        override suspend fun clear() {
            clears++
            saved = null
        }
    }

    private val scope = RuntimeScope("acc_1", "ws_1")

    @Test
    fun saveAndReadHitPreservesNormalizedOriginShardAndRemainingLifetime() = runTest {
        val store = MemoryStore()
        var nowMs = 1_000_000L
        var nowNs = 10_000_000_000L
        val cache = StreamsGrantCache(
            encrypted = store,
            site = "https://backend.lody.ai",
            nowMillis = { nowMs },
            nowNanos = { nowNs },
        )

        val original = ShortLivedGrant(
            token = "streams-tok-1",
            gatewayBaseUrl = "https://Streams.Lody.AI/",
            expiresIn = 600,
            receivedAtNanos = nowNs,
            shardHostSuffix = "Shards.Lody.AI",
            routeCandidates = listOf("tokyo"),
        )
        cache.save(scope, "auth-token-1", original)
        assertNotNull(store.saved)

        // Advance wall clock by 100s -> 500s remaining (> 60s).
        nowMs += 100_000L
        nowNs += 100_000_000_000L
        val restored = cache.read(scope, "auth-token-1")
        assertNotNull(restored)
        assertEquals("streams-tok-1", restored!!.token)
        assertEquals("https://streams.lody.ai", restored.gatewayBaseUrl)
        assertEquals("shards.lody.ai", restored.shardHostSuffix)
        assertEquals(listOf("tokyo"), restored.routeCandidates)
        assertEquals(500, restored.remainingSeconds(nowNs))
    }

    @Test
    fun remainingAtOrBelowSixtySecondsIsNotSavedAndReturnsMissOnRead() = runTest {
        val store = MemoryStore()
        var nowMs = 1_000_000L
        val nowNs = 10_000_000_000L
        val cache = StreamsGrantCache(
            encrypted = store,
            site = "https://backend.lody.ai",
            nowMillis = { nowMs },
            nowNanos = { nowNs },
        )

        // 60s grant must not be persisted.
        cache.save(scope, "auth-token-1", ShortLivedGrant("short-tok", "https://streams.lody.ai", 60, receivedAtNanos = nowNs))
        assertNull(store.saved)

        // 120s grant is persisted.
        cache.save(scope, "auth-token-1", ShortLivedGrant("ok-tok", "https://streams.lody.ai", 120, receivedAtNanos = nowNs))
        assertNotNull(store.saved)

        // At 59s elapsed -> 61s remaining -> hit.
        nowMs += 59_000L
        assertEquals("ok-tok", cache.read(scope, "auth-token-1")?.token)

        // At 60s elapsed -> 60s remaining -> miss.
        nowMs += 1_000L
        assertNull(cache.read(scope, "auth-token-1"))

        // Past expiry -> miss.
        nowMs += 100_000L
        assertNull(cache.read(scope, "auth-token-1"))
    }

    @Test
    fun lifetimeAbove86400SecondsIsClampedOnSaveAndRejectedOnClockRewind() = runTest {
        val store = MemoryStore()
        var nowMs = 10_000_000L
        val nowNs = 5_000_000_000L
        val cache = StreamsGrantCache(
            encrypted = store,
            site = "https://backend.lody.ai",
            nowMillis = { nowMs },
            nowNanos = { nowNs },
        )

        // Saving a lifetime > 86_400s clamps expiresAtMs to nowMs + 86_400s.
        cache.save(
            scope = scope,
            authToken = "auth-token-1",
            token = "clamped-tok",
            gatewayBaseUrl = "https://streams.lody.ai",
            expiresInSeconds = 200_000L,
        )
        val clamped = cache.read(scope, "auth-token-1")
        assertNotNull(clamped)
        assertEquals(86_400, clamped!!.expiresIn)

        // If wall clock rewinds so remaining > 86_400s, read returns miss.
        nowMs -= 1_000L
        assertNull(cache.read(scope, "auth-token-1"))
    }

    @Test
    fun mismatchesInAuthTokenAccountWorkspaceOrBackendSiteReturnMiss() = runTest {
        val store = MemoryStore()
        val nowMs = 1_000_000L
        val nowNs = 1_000_000_000L
        val prodCache = StreamsGrantCache(
            encrypted = store,
            site = "https://backend.lody.ai",
            nowMillis = { nowMs },
            nowNanos = { nowNs },
        )
        prodCache.save(scope, "auth-token-A", ShortLivedGrant("tok", "https://streams.lody.ai", 600, receivedAtNanos = nowNs))

        // Exact match hits.
        assertNotNull(prodCache.read(scope, "auth-token-A"))
        // Auth token digest mismatch misses.
        assertNull(prodCache.read(scope, "auth-token-B"))
        // Account mismatch misses.
        assertNull(prodCache.read(RuntimeScope("acc_2", "ws_1"), "auth-token-A"))
        // Workspace mismatch misses.
        assertNull(prodCache.read(RuntimeScope("acc_1", "ws_2"), "auth-token-A"))
        // Backend/site mismatch misses.
        val stagingCache = StreamsGrantCache(
            encrypted = store,
            site = "https://staging.lody.ai",
            nowMillis = { nowMs },
            nowNanos = { nowNs },
        )
        assertNull(stagingCache.read(scope, "auth-token-A"))
    }

    @Test
    fun invalidGatewayCorruptedPayloadAndClearFailClosed() = runTest {
        val store = MemoryStore()
        val nowMs = 1_000_000L
        val nowNs = 1_000_000_000L
        val cache = StreamsGrantCache(
            encrypted = store,
            site = "https://backend.lody.ai",
            nowMillis = { nowMs },
            nowNanos = { nowNs },
        )

        // Malformed / non-HTTPS / local gateway is refused by StreamAccess before saving.
        cache.save(scope, "auth-token", ShortLivedGrant("tok", "http://streams.lody.ai", 600, receivedAtNanos = nowNs))
        assertNull(store.saved)
        cache.save(scope, "auth-token", ShortLivedGrant("tok", "https://streams.local", 600, receivedAtNanos = nowNs))
        assertNull(store.saved)

        // Corrupted payload is cleared and returns null.
        store.saved = Credential("not-valid-base64-json!!!")
        assertNull(cache.read(scope, "auth-token"))
        assertNull(store.saved)
        assertEquals(1, store.clears)

        // Keystore read failure returns null instead of crashing.
        store.failRead = true
        assertNull(cache.read(scope, "auth-token"))
        store.failRead = false

        // Explicit clear deletes cached entry.
        cache.save(scope, "auth-token", ShortLivedGrant("tok", "https://streams.lody.ai", 600, receivedAtNanos = nowNs))
        assertNotNull(store.saved)
        cache.clear()
        assertNull(store.saved)
    }
}
