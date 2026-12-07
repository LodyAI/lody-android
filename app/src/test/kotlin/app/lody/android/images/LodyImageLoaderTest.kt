package app.lody.android.images

import android.app.Application
import android.content.Context
import app.lody.android.auth.AuthSnapshot
import app.lody.android.chat.shouldFallbackToOriginal
import app.lody.android.runtime.TurnImage
import coil3.annotation.ExperimentalCoilApi
import coil3.network.CacheStrategy
import coil3.network.HttpException
import coil3.network.NetworkHeaders
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.request.Options
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import sun.misc.Unsafe
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalCoilApi::class)
class LodyImageLoaderTest {
    private val workerUrl = "https://worker.lody.ai".toHttpUrl()

    @Test
    fun sessionImageUrlsMatchEndpointFormatAndRejectSpoofedOrTraversalPaths() {
        val image = TurnImage(
            id = "img/1 2",
            fileName = "shot.png",
            storageSessionId = "sess a",
            width = 600,
            height = 400,
        )
        val original = SessionImageUrls.original("ws-1", "ignored", image, workerBase = "https://worker.lody.ai/")
        val thumb = SessionImageUrls.thumbnail("ws-1", "ignored", image, width = 768, workerBase = "https://worker.lody.ai")

        assertEquals("https://worker.lody.ai/api/workspaces/ws-1/session-images/sess%20a/img%2F1%202", original)
        assertEquals(
            "https://worker.lody.ai/api/workspaces/ws-1/session-images/sess%20a/img%2F1%202/thumbnail?width=768&fit=scale-down&quality=85",
            thumb,
        )

        assertTrue(SessionImageUrls.isAuthenticatedLodyImage(original.toHttpUrl(), workerUrl))
        assertTrue(SessionImageUrls.isAuthenticatedLodyImage(thumb.toHttpUrl(), workerUrl))
        assertEquals("ws-1", SessionImageUrls.parseAuthenticatedWorkspaceId(original.toHttpUrl(), workerUrl))
        assertEquals("img/1 2", SessionImageUrls.extractSessionImageId(thumb.toHttpUrl(), workerUrl))

        val encodedWs = "https://worker.lody.ai/api/workspaces/ws%201/session-images/s1/img1".toHttpUrl()
        assertEquals("ws 1", SessionImageUrls.parseAuthenticatedWorkspaceId(encodedWs, workerUrl))

        val invalidUrls = listOf(
            "http://worker.lody.ai/api/workspaces/ws-1/session-images/s1/img1",
            "https://worker.lody.ai:8443/api/workspaces/ws-1/session-images/s1/img1",
            "https://evil.example/api/workspaces/ws-1/session-images/s1/img1",
            "https://user:pass@worker.lody.ai/api/workspaces/ws-1/session-images/s1/img1",
            "https://worker.lody.ai/api/workspaces/ws-1/session-images-extra/s1/img1",
            "https://worker.lody.ai/api/workspaces/ws-1/session-images/s1/img1/other",
            "https://worker.lody.ai/api/workspaces/ws-1/session-images/s1/img1/thumbnail/extra",
            "https://worker.lody.ai/api/workspaces/ws-1/session-images/s1/img1/",
            "https://worker.lody.ai/api/workspaces//session-images/s1/img1",
            "https://worker.lody.ai/api/workspaces/ws-1/session-images//img1",
            "https://worker.lody.ai/api/workspaces/%2e%2e/session-images/s1/img1",
            "https://worker.lody.ai/api/workspaces/ws-1/session-images/%2e/img1",
        )
        for (candidate in invalidUrls) {
            assertFalse("Expected rejected: $candidate", SessionImageUrls.isAuthenticatedLodyImage(candidate.toHttpUrl(), workerUrl))
            assertNull("Expected null workspace: $candidate", SessionImageUrls.parseAuthenticatedWorkspaceId(candidate.toHttpUrl(), workerUrl))
        }
    }

    @Test
    fun publicImageGuardEnforcesHttpsNoUserInfoHeaderStrippingAndFailClosedCap() {
        val server = MockWebServer()
        server.start()
        try {
            val baseUrl = server.url("/")
            val httpClient = OkHttpClient.Builder()
                .addNetworkInterceptor(PublicImageGuardInterceptor(maxBytes = 100, requireHttps = true))
                .build()
            try {
                httpClient.newCall(Request.Builder().url(server.url("/avatar.png")).build()).execute()
                fail("Expected http rejection")
            } catch (expected: IOException) {
                assertEquals("non_https_public_image", expected.message)
            }
            assertEquals(0, server.requestCount)

            val permissiveSchemeClient = OkHttpClient.Builder()
                .addNetworkInterceptor(PublicImageGuardInterceptor(maxBytes = 16, requireHttps = false))
                .build()

            try {
                val userInfoUrl = baseUrl.newBuilder().username("u").password("p").addPathSegment("a.png").build()
                permissiveSchemeClient.newCall(Request.Builder().url(userInfoUrl).build()).execute()
                fail("Expected userInfo rejection")
            } catch (expected: IOException) {
                assertEquals("userinfo_not_allowed", expected.message)
            }
            assertEquals(0, server.requestCount)

            // Strips Authorization and Cookie on wire request.
            val payload = ByteArray(10) { it.toByte() }
            server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(payload)))
            permissiveSchemeClient.newCall(
                Request.Builder()
                    .url(server.url("/public.png"))
                    .header("Authorization", "Bearer leak")
                    .header("Cookie", "sid=leak")
                    .build(),
            ).execute().use { response ->
                assertEquals(200, response.code)
                assertArrayEquals(payload, response.body.bytes())
            }
            val recorded = server.takeRequest()
            assertNull(recorded.getHeader("Authorization"))
            assertNull(recorded.getHeader("Cookie"))

            // Fails closed when Content-Length > maxBytes.
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Length", "17")
                    .setBody(Buffer().write(ByteArray(17))),
            )
            try {
                permissiveSchemeClient.newCall(Request.Builder().url(server.url("/too-big-header")).build()).execute()
                fail("Expected fail-closed Content-Length rejection")
            } catch (expected: IOException) {
                assertEquals("image_too_large", expected.message)
            }

            // Fails closed (throws, never truncates) when chunked stream exceeds maxBytes.
            server.enqueue(MockResponse().setChunkedBody(Buffer().write(ByteArray(32) { 1 }), 8))
            permissiveSchemeClient.newCall(Request.Builder().url(server.url("/too-big-stream")).build()).execute().use { response ->
                try {
                    response.body.bytes()
                    fail("Expected fail-closed streaming rejection")
                } catch (expected: IOException) {
                    assertEquals("image_too_large", expected.message)
                }
            }
        } finally {
            server.shutdown()
        }
    }

    @Volatile private var testSnapshot: AuthSnapshot? = null

    @Test
    fun sessionAuthInterceptorFencesUnverifiedNonPlaintextRedirectsEpochChangesAndSize() {
        val server = MockWebServer()
        server.start()
        try {
            val testWorkerUrl = server.url("/")
            testSnapshot = null
            val client = OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .addInterceptor(SessionAuthInterceptor({ testSnapshot }, testWorkerUrl, maxBytes = 20))
                .build()

            val targetUrl = server.url("/api/workspaces/ws-1/session-images/s1/img1")

            // Null session rejects without touching network.
            try {
                client.newCall(Request.Builder().url(targetUrl).build()).execute()
                fail("Expected unverified rejection")
            } catch (expected: IOException) {
                assertEquals("account_unverified", expected.message)
            }
            assertEquals(0, server.requestCount)

            // Non-plaintext workspace rejects without touching network.
            testSnapshot = AuthSnapshot(epoch = 1, accountId = "u1", token = "secret-1", plaintextWorkspaceIds = setOf("ws-other"))
            try {
                client.newCall(Request.Builder().url(targetUrl).build()).execute()
                fail("Expected non-plaintext rejection")
            } catch (expected: IOException) {
                assertEquals("workspace_not_plaintext", expected.message)
            }
            assertEquals(0, server.requestCount)

            // Valid plaintext session sends bearer and reads body.
            testSnapshot = AuthSnapshot(epoch = 1, accountId = "u1", token = "secret-1", plaintextWorkspaceIds = setOf("ws-1"))
            val okBytes = ByteArray(12) { (it + 1).toByte() }
            server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(okBytes)))
            client.newCall(
                Request.Builder().url(targetUrl).header("Cookie", "bad=1").build(),
            ).execute().use { response ->
                assertEquals(200, response.code)
                assertArrayEquals(okBytes, response.body.bytes())
            }
            val authReq = server.takeRequest()
            assertEquals("Bearer secret-1", authReq.getHeader("Authorization"))
            assertNull(authReq.getHeader("Cookie"))

            // 302 redirect fails closed without following or leaking bearer token.
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/other"))
            try {
                client.newCall(Request.Builder().url(targetUrl).build()).execute()
                fail("Expected redirect rejection")
            } catch (expected: IOException) {
                assertEquals("redirect_not_allowed", expected.message)
            }
            server.takeRequest()
            assertEquals(2, server.requestCount)

            // Epoch change during streaming aborts with account_changed.
            server.enqueue(MockResponse().setChunkedBody(Buffer().write(ByteArray(16) { 2 }), 4))
            client.newCall(Request.Builder().url(targetUrl).build()).execute().use { response ->
                val src = response.body.source()
                assertTrue(src.read(Buffer(), 4) > 0)
                testSnapshot = AuthSnapshot(epoch = 2, accountId = "u2", token = "secret-2", plaintextWorkspaceIds = setOf("ws-1"))
                try {
                    src.readByteArray()
                    fail("Expected account_changed abort during streaming")
                } catch (expected: IOException) {
                    assertEquals("account_changed", expected.message)
                }
            }
            server.takeRequest()

            // Oversized authenticated response fails closed.
            testSnapshot = AuthSnapshot(epoch = 3, accountId = "u1", token = "secret-3", plaintextWorkspaceIds = setOf("ws-1"))
            server.enqueue(MockResponse().setChunkedBody(Buffer().write(ByteArray(25) { 3 }), 5))
            client.newCall(Request.Builder().url(targetUrl).build()).execute().use { response ->
                try {
                    response.body.bytes()
                    fail("Expected fail-closed limit")
                } catch (expected: IOException) {
                    assertEquals("image_too_large", expected.message)
                }
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun cacheStrategyGatesAuthenticatedResponsesAndAppliesCacheControlToPublicUrls() = runTest {
        testSnapshot = null
        val strategy = LodyImageCacheStrategy({ testSnapshot }, workerUrl)
        val options = Options(stubContext())

        val authUrl = "https://worker.lody.ai/api/workspaces/ws-1/session-images/s1/img1"
        val authReq = NetworkRequest(url = authUrl)
        val okResp = NetworkResponse(code = 200, headers = NetworkHeaders.EMPTY)

        // Null session refuses cached read and disables write.
        val unverifiedRead = strategy.read(okResp, authReq, options)
        assertSame(authReq, unverifiedRead.request)
        assertNull(unverifiedRead.response)
        assertEquals(CacheStrategy.WriteResult.DISABLED, strategy.write(null, authReq, okResp, options))

        // E2EE / missing workspace refuses cached read and disables write.
        testSnapshot = AuthSnapshot(epoch = 1, accountId = "u1", token = "t", plaintextWorkspaceIds = setOf("other"))
        assertNull(strategy.read(okResp, authReq, options).response)
        assertEquals(CacheStrategy.WriteResult.DISABLED, strategy.write(null, authReq, okResp, options))

        // Verified plaintext hits cache, caches 200, and rejects 502/302 writes.
        testSnapshot = AuthSnapshot(epoch = 1, accountId = "u1", token = "t", plaintextWorkspaceIds = setOf("ws-1"))
        assertSame(okResp, strategy.read(okResp, authReq, options).response)
        assertEquals(CacheStrategy.WriteResult(okResp), strategy.write(null, authReq, okResp, options))
        assertEquals(
            CacheStrategy.WriteResult.DISABLED,
            strategy.write(null, authReq, NetworkResponse(code = 502), options),
        )
        assertEquals(
            CacheStrategy.WriteResult.DISABLED,
            strategy.write(null, authReq, NetworkResponse(code = 302), options),
        )

        // Public URL respects HTTP Cache-Control.
        val publicReq = NetworkRequest(url = "https://avatars.githubusercontent.com/u/1")
        val noStoreResp = NetworkResponse(
            code = 200,
            headers = NetworkHeaders.Builder().set("Cache-Control", "no-store").build(),
        )
        assertEquals(CacheStrategy.WriteResult.DISABLED, strategy.write(null, publicReq, noStoreResp, options))

        val now = System.currentTimeMillis()
        val httpDate = DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now())
        val freshResp = NetworkResponse(
            code = 200,
            requestMillis = now,
            responseMillis = now,
            headers = NetworkHeaders.Builder()
                .set("Date", httpDate)
                .set("Cache-Control", "max-age=3600")
                .build(),
        )
        assertNotNull(strategy.write(null, publicReq, freshResp, options).response)
        assertNotNull(strategy.read(freshResp, publicReq, options).response)
    }

    @Test
    fun thumbnailFallbackSkipsCancellationPermanentAndFatalErrors() {
        assertTrue(shouldFallbackToOriginal(HttpException(NetworkResponse(code = 502))))
        assertTrue(shouldFallbackToOriginal(HttpException(NetworkResponse(code = 503))))
        assertTrue(shouldFallbackToOriginal(IOException("timeout")))
        for (status in listOf(401, 403, 404, 410)) {
            assertFalse("HTTP $status must not fall back", shouldFallbackToOriginal(HttpException(NetworkResponse(code = status))))
        }
        val perm = PermanentImageFetchException("account_changed")
        assertFalse(perm.readRetryable)
        assertFalse(shouldFallbackToOriginal(PermanentImageFetchException("image_too_large")))
        assertFalse(shouldFallbackToOriginal(IllegalStateException("decode")))
        assertFalse(shouldFallbackToOriginal(CancellationException("cancelled")))
        assertFalse(shouldFallbackToOriginal(OutOfMemoryError("oom")))
    }

    @Test
    fun originalFromThumbnailExtractsOriginalUrlWithPercentEncodingAndCustomPrefix() {
        val image = TurnImage(id = "img/1 2", fileName = "shot.png", storageSessionId = null, width = 100, height = 100)
        val encodedThumb = SessionImageUrls.thumbnail("ws 1", "sess/1", image, width = 768, workerBase = "https://worker.lody.ai")
        val encodedOriginal = SessionImageUrls.original("ws 1", "sess/1", image, workerBase = "https://worker.lody.ai")
        assertEquals(
            encodedOriginal,
            SessionImageUrls.originalFromThumbnail(encodedThumb.toHttpUrl(), workerUrl)?.toString(),
        )

        val prefixedWorker = "https://edge.example.com/proxy".toHttpUrl()
        val prefixedThumb = SessionImageUrls.thumbnail("ws-1", "s1", TurnImage("img1", "a.png", null, 10, 10), workerBase = "https://edge.example.com/proxy")
        val prefixedOrig = SessionImageUrls.original("ws-1", "s1", TurnImage("img1", "a.png", null, 10, 10), workerBase = "https://edge.example.com/proxy")
        assertEquals(
            prefixedOrig,
            SessionImageUrls.originalFromThumbnail(prefixedThumb.toHttpUrl(), prefixedWorker)?.toString(),
        )

        // Original URL itself and non-worker URLs return null.
        assertNull(SessionImageUrls.originalFromThumbnail(encodedOriginal.toHttpUrl(), workerUrl))
        assertNull(SessionImageUrls.originalFromThumbnail("https://evil.com/api/workspaces/w/session-images/s/i/thumbnail".toHttpUrl(), workerUrl))
    }

    @Test
    fun thumbnailFailureCacheEnforcesTtlMaxEntriesAndClear() {
        val cache = SessionThumbnailFailureCache(maxEntries = 2, ttlMs = 1_000L)
        cache.markFailed("k1", nowMs = 100L)
        assertTrue(cache.isMarkedFailed("k1", nowMs = 100L))
        assertTrue(cache.isMarkedFailed("k1", nowMs = 1_099L))
        assertFalse(cache.isMarkedFailed("k1", nowMs = 1_100L))

        cache.markFailed("a", nowMs = 2_000L)
        cache.markFailed("b", nowMs = 2_001L)
        cache.markFailed("c", nowMs = 2_002L)
        assertFalse(cache.isMarkedFailed("a", nowMs = 2_003L))
        assertTrue(cache.isMarkedFailed("b", nowMs = 2_003L))
        assertTrue(cache.isMarkedFailed("c", nowMs = 2_003L))

        cache.clear()
        assertFalse(cache.isMarkedFailed("b", nowMs = 2_003L))
        assertFalse(cache.isMarkedFailed("c", nowMs = 2_003L))
    }

    private fun stubContext(): Context {
        val field = Unsafe::class.java.getDeclaredField("theUnsafe")
        field.isAccessible = true
        val unsafe = field.get(null) as Unsafe
        return unsafe.allocateInstance(Application::class.java) as Context
    }
}
