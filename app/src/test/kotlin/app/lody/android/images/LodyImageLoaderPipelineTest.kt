package app.lody.android.images

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.lody.android.auth.AuthSnapshot
import app.lody.android.chat.ImageLoadErrorAction
import app.lody.android.chat.isRetryableImageError
import app.lody.android.chat.nextImageErrorAction
import app.lody.android.chat.shouldFallbackToOriginal
import app.lody.android.runtime.TurnImage
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.decode.BitmapFactoryDecoder
import coil3.decode.DataSource
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.HttpException
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.serviceLoaderEnabled
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.file.Files
import java.util.Base64

/**
 * End-to-end Coil 3 pipeline wiring test verifying that guard/fence rejections arrive at
 * [ErrorResult.throwable] as unwrapped [PermanentImageFetchException] and HTTP status errors
 * arrive as [HttpException] matching the PR #197 error classification contract.
 */
@OptIn(ExperimentalCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class LodyImageLoaderPipelineTest {
    @Volatile
    private var snapshot: AuthSnapshot? = null

    @Test
    fun imageLoaderPreservesUnwrappedPermanentFenceAndHttpExceptionsInErrorResult() = runBlocking {
        val server = MockWebServer()
        server.start()
        val workerUrl = server.url("/")
        val baseClient = OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        val authenticatedClient = baseClient.newBuilder()
            .addInterceptor(SessionAuthInterceptor({ snapshot }, workerUrl, maxBytes = 64L))
            .build()
        val publicClient = baseClient.newBuilder()
            .addNetworkInterceptor(PublicImageGuardInterceptor(maxBytes = 64L, requireHttps = false))
            .build()
        val callFactory = Call.Factory { req ->
            if (SessionImageUrls.isAuthenticatedLodyImage(req.url, workerUrl)) {
                authenticatedClient.newCall(req)
            } else {
                publicClient.newCall(req)
            }
        }
        val context: Context = ApplicationProvider.getApplicationContext()
        val imageLoader = ImageLoader.Builder(context)
            .serviceLoaderEnabled(false)
            .memoryCache(null)
            .diskCache(null)
            .components {
                add(
                    OkHttpNetworkFetcherFactory(
                        callFactory = { callFactory },
                        cacheStrategy = { LodyImageCacheStrategy({ snapshot }, workerUrl) },
                    ),
                )
            }
            .build()

        val authThumbUrl = server.url("/api/workspaces/ws-1/session-images/s1/img1/thumbnail?width=768").toString()
        val authOriginalUrl = server.url("/api/workspaces/ws-1/session-images/s1/img1").toString()

        try {
            // 1. Unverified snapshot fails closed at SessionAuthInterceptor with unwrapped PermanentImageFetchException.
            snapshot = null
            val unverified = imageLoader.execute(ImageRequest.Builder(context).data(authThumbUrl).build()) as ErrorResult
            val unverifiedErr = unverified.throwable
            assertTrue("Expected PermanentImageFetchException, got $unverifiedErr", unverifiedErr is PermanentImageFetchException)
            assertEquals("account_unverified", (unverifiedErr as PermanentImageFetchException).code)
            assertFalse(unverifiedErr.readRetryable)
            assertFalse(isRetryableImageError(unverifiedErr))
            assertFalse(shouldFallbackToOriginal(unverifiedErr))
            assertEquals(ImageLoadErrorAction.Fail(retryable = false), nextImageErrorAction(unverifiedErr, retryAttempt = 0))
            assertEquals(0, server.requestCount)

            // 2. Authenticated 302 redirect rejects without following or wrapping.
            snapshot = AuthSnapshot(epoch = 1L, accountId = "u1", token = "tok-1", plaintextWorkspaceIds = setOf("ws-1"))
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/other"))
            val redirect = imageLoader.execute(ImageRequest.Builder(context).data(authOriginalUrl).build()) as ErrorResult
            val redirectErr = redirect.throwable
            assertTrue("Expected PermanentImageFetchException, got $redirectErr", redirectErr is PermanentImageFetchException)
            assertEquals("redirect_not_allowed", (redirectErr as PermanentImageFetchException).code)
            assertFalse(redirectErr.readRetryable)
            assertFalse(isRetryableImageError(redirectErr))
            assertFalse(shouldFallbackToOriginal(redirectErr))
            assertEquals(ImageLoadErrorAction.Fail(retryable = false), nextImageErrorAction(redirectErr, retryAttempt = 0))

            // 3. Authenticated oversized body triggers fail-closed image_too_large.
            server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(ByteArray(128) { 1 })))
            val tooLarge = imageLoader.execute(ImageRequest.Builder(context).data(authOriginalUrl).build()) as ErrorResult
            val tooLargeErr = tooLarge.throwable
            assertTrue("Expected PermanentImageFetchException, got $tooLargeErr", tooLargeErr is PermanentImageFetchException)
            assertEquals("image_too_large", (tooLargeErr as PermanentImageFetchException).code)
            assertFalse(tooLargeErr.readRetryable)
            assertFalse(isRetryableImageError(tooLargeErr))
            assertFalse(shouldFallbackToOriginal(tooLargeErr))
            assertEquals(ImageLoadErrorAction.Fail(retryable = false), nextImageErrorAction(tooLargeErr, retryAttempt = 0))

            // 4. Authenticated HTTP 502 surfaces HttpException(502), supports thumbnail fallback, and retries with Media backoff.
            server.enqueue(MockResponse().setResponseCode(502).setBody("Failed to resize image"))
            val err502 = imageLoader.execute(ImageRequest.Builder(context).data(authThumbUrl).build()) as ErrorResult
            val http502 = err502.throwable
            assertTrue("Expected HttpException, got $http502", http502 is HttpException)
            assertEquals(502, (http502 as HttpException).response.code)
            assertTrue(shouldFallbackToOriginal(http502))
            assertEquals(ImageLoadErrorAction.RetryAfter(1_000L, 1), nextImageErrorAction(http502, retryAttempt = 0))

            // 5. Authenticated HTTP 404 surfaces HttpException(404) and stops immediately without fallback or retry.
            server.enqueue(MockResponse().setResponseCode(404))
            val err404 = imageLoader.execute(ImageRequest.Builder(context).data(authThumbUrl).build()) as ErrorResult
            val http404 = err404.throwable
            assertTrue("Expected HttpException, got $http404", http404 is HttpException)
            assertEquals(404, (http404 as HttpException).response.code)
            assertFalse(shouldFallbackToOriginal(http404))
            assertFalse(isRetryableImageError(http404))
            assertEquals(ImageLoadErrorAction.Fail(retryable = false), nextImageErrorAction(http404, retryAttempt = 0))
        } finally {
            imageLoader.shutdown()
            server.shutdown()
        }
    }

    @Test
    fun thumbnailFetcherReusesCachedOriginalFromDiskAndEnforcesFailureAndFenceContracts() = runBlocking {
        val server = MockWebServer()
        server.start()
        val workerUrl = server.url("/")
        val tempDir = Files.createTempDirectory("coil-thumb-pipeline-test").toFile()
        val context: Context = ApplicationProvider.getApplicationContext()
        val failureCache = SessionThumbnailFailureCache()
        var nowMs = 1_000L

        val baseClient = OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        val authenticatedClient = baseClient.newBuilder()
            .addInterceptor(SessionAuthInterceptor({ snapshot }, workerUrl, maxBytes = 64 * 1024L))
            .build()
        val publicClient = baseClient.newBuilder()
            .addNetworkInterceptor(PublicImageGuardInterceptor(maxBytes = 64 * 1024L, requireHttps = false))
            .build()
        val callFactory = Call.Factory { req ->
            if (SessionImageUrls.isAuthenticatedLodyImage(req.url, workerUrl)) {
                authenticatedClient.newCall(req)
            } else {
                publicClient.newCall(req)
            }
        }
        val networkFetcherFactory = OkHttpNetworkFetcherFactory(
            callFactory = { callFactory },
            cacheStrategy = { LodyImageCacheStrategy({ snapshot }, workerUrl) },
        )
        val imageLoader = ImageLoader.Builder(context)
            .serviceLoaderEnabled(false)
            .memoryCache { MemoryCache.Builder().maxSizeBytes(4 * 1024 * 1024L).build() }
            .diskCache { DiskCache.Builder().directory(tempDir.toOkioPath()).maxSizeBytes(8 * 1024 * 1024L).build() }
            .components {
                // Robolectric's ShadowImageDecoder fails on stream-backed ImageDecoder; BitmapFactoryDecoder exercises real decode + DiskCache.
                add(BitmapFactoryDecoder.Factory())
                add(
                    SessionThumbnailFetcher.Factory(
                        networkFetcherFactory = networkFetcherFactory,
                        snapshotProvider = { snapshot },
                        workerUrl = workerUrl,
                        failedThumbnails = failureCache,
                        clock = { nowMs },
                    ),
                )
                add(networkFetcherFactory)
            }
            .build()

        val pngBytes = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGP4z8DwHwAFAAH/iZk9HQAAAABJRU5ErkJggg==",
        )
        fun pngResponse() = MockResponse()
            .setResponseCode(200)
            .addHeader("Content-Type", "image/png")
            .setBody(Buffer().write(pngBytes))

        try {
            snapshot = AuthSnapshot(epoch = 1L, accountId = "u1", token = "tok-1", plaintextWorkspaceIds = setOf("ws-1"))

            // 1. Thumbnail 502 falls back to original inside the same execute() and persists originalDiskKey;
            // re-opening with empty RAM hits DataSource.DISK directly with 0 new network requests.
            val thumbUrl1 = server.url("/api/workspaces/ws-1/session-images/s1/img1/thumbnail?width=768&fit=scale-down&quality=85").toString()
            val req1 = ImageRequest.Builder(context)
                .data(thumbUrl1)
                .memoryCacheKey("u1:$thumbUrl1")
                .diskCacheKey("u1:$thumbUrl1")
                .build()
            server.enqueue(MockResponse().setResponseCode(502).setBody("resize failed"))
            server.enqueue(pngResponse())

            val firstResult = imageLoader.execute(req1)
            assertTrue("Expected SuccessResult, got $firstResult", firstResult is SuccessResult)
            assertEquals(2, server.requestCount)
            assertEquals("/api/workspaces/ws-1/session-images/s1/img1/thumbnail?width=768&fit=scale-down&quality=85", server.takeRequest().path)
            assertEquals("/api/workspaces/ws-1/session-images/s1/img1", server.takeRequest().path)

            imageLoader.memoryCache?.clear()
            val diskReload = imageLoader.execute(req1) as SuccessResult
            assertEquals(DataSource.DISK, diskReload.dataSource)
            assertEquals(2, server.requestCount)

            // 4 (using populated disk cache from img1): downgrading workspace to non-plaintext or switching
            // accountId rejects the cached original disk snapshot fail-closed with 0 network requests.
            imageLoader.memoryCache?.clear()
            snapshot = AuthSnapshot(epoch = 1L, accountId = "u1", token = "tok-1", plaintextWorkspaceIds = emptySet())
            val degradedErr = (imageLoader.execute(req1) as ErrorResult).throwable as PermanentImageFetchException
            assertEquals("workspace_not_plaintext", degradedErr.code)
            assertEquals(2, server.requestCount)

            snapshot = AuthSnapshot(epoch = 2L, accountId = "u2", token = "tok-2", plaintextWorkspaceIds = setOf("ws-1"))
            val staleAccountErr = (imageLoader.execute(req1) as ErrorResult).throwable as PermanentImageFetchException
            assertEquals("account_changed", staleAccountErr.code)
            assertEquals(2, server.requestCount)

            // 2. Thumbnail 502 + original 503 remembers the failed thumbnail; retry skips /thumbnail (no 2x load).
            snapshot = AuthSnapshot(epoch = 1L, accountId = "u1", token = "tok-1", plaintextWorkspaceIds = setOf("ws-1"))
            val thumbUrl2 = server.url("/api/workspaces/ws-1/session-images/s1/img2/thumbnail?width=768&fit=scale-down&quality=85").toString()
            val req2 = ImageRequest.Builder(context)
                .data(thumbUrl2)
                .memoryCacheKey("u1:$thumbUrl2")
                .diskCacheKey("u1:$thumbUrl2")
                .build()
            server.enqueue(MockResponse().setResponseCode(502).setBody("resize failed"))
            server.enqueue(MockResponse().setResponseCode(503).setBody("origin busy"))
            val transientErr = (imageLoader.execute(req2) as ErrorResult).throwable as HttpException
            assertEquals(503, transientErr.response.code)
            assertEquals(4, server.requestCount)
            assertEquals("/api/workspaces/ws-1/session-images/s1/img2/thumbnail?width=768&fit=scale-down&quality=85", server.takeRequest().path)
            assertEquals("/api/workspaces/ws-1/session-images/s1/img2", server.takeRequest().path)

            nowMs += 1_000L
            server.enqueue(pngResponse())
            val retryResult = imageLoader.execute(req2) as SuccessResult
            assertEquals(DataSource.NETWORK, retryResult.dataSource)
            assertEquals(5, server.requestCount)
            assertEquals("/api/workspaces/ws-1/session-images/s1/img2", server.takeRequest().path)

            // 3. Permanent HTTP 404 or null snapshot stops immediately without falling back to /original.
            val thumbUrl3 = server.url("/api/workspaces/ws-1/session-images/s1/img3/thumbnail?width=768&fit=scale-down&quality=85").toString()
            val req3 = ImageRequest.Builder(context)
                .data(thumbUrl3)
                .memoryCacheKey("u1:$thumbUrl3")
                .diskCacheKey("u1:$thumbUrl3")
                .build()
            server.enqueue(MockResponse().setResponseCode(404))
            val err404 = (imageLoader.execute(req3) as ErrorResult).throwable as HttpException
            assertEquals(404, err404.response.code)
            assertEquals(6, server.requestCount)
            assertEquals("/api/workspaces/ws-1/session-images/s1/img3/thumbnail?width=768&fit=scale-down&quality=85", server.takeRequest().path)

            snapshot = null
            val unverified = (imageLoader.execute(req3) as ErrorResult).throwable as PermanentImageFetchException
            assertEquals("account_unverified", unverified.code)
            assertEquals(6, server.requestCount)
        } finally {
            imageLoader.shutdown()
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun thumbnailFetcherPreservesEncodedOriginalKeyParityAndDoesNotCacheIoFailures() = runBlocking {
        val server = MockWebServer()
        server.start()
        val workerUrl = server.url("/")
        val tempDir = Files.createTempDirectory("coil-thumb-parity-io-test").toFile()
        val context: Context = ApplicationProvider.getApplicationContext()
        val failureCache = SessionThumbnailFailureCache()
        var nowMs = 10_000L

        val baseClient = OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build()
        val authenticatedClient = baseClient.newBuilder()
            .addInterceptor(SessionAuthInterceptor({ snapshot }, workerUrl, maxBytes = 64 * 1024L))
            .build()
        val publicClient = baseClient.newBuilder()
            .addNetworkInterceptor(PublicImageGuardInterceptor(maxBytes = 64 * 1024L, requireHttps = false))
            .build()
        val callFactory = Call.Factory { req ->
            if (SessionImageUrls.isAuthenticatedLodyImage(req.url, workerUrl)) {
                authenticatedClient.newCall(req)
            } else {
                publicClient.newCall(req)
            }
        }
        val networkFetcherFactory = OkHttpNetworkFetcherFactory(
            callFactory = { callFactory },
            cacheStrategy = { LodyImageCacheStrategy({ snapshot }, workerUrl) },
        )
        val imageLoader = ImageLoader.Builder(context)
            .serviceLoaderEnabled(false)
            .memoryCache { MemoryCache.Builder().maxSizeBytes(4 * 1024 * 1024L).build() }
            .diskCache { DiskCache.Builder().directory(tempDir.toOkioPath()).maxSizeBytes(8 * 1024 * 1024L).build() }
            .components {
                add(BitmapFactoryDecoder.Factory())
                add(
                    SessionThumbnailFetcher.Factory(
                        networkFetcherFactory = networkFetcherFactory,
                        snapshotProvider = { snapshot },
                        workerUrl = workerUrl,
                        failedThumbnails = failureCache,
                        clock = { nowMs },
                    ),
                )
                add(networkFetcherFactory)
            }
            .build()

        val pngBytes = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGP4z8DwHwAFAAH/iZk9HQAAAABJRU5ErkJggg==",
        )
        fun pngResponse() = MockResponse()
            .setResponseCode(200)
            .addHeader("Content-Type", "image/png")
            .setBody(Buffer().write(pngBytes))

        try {
            snapshot = AuthSnapshot(epoch = 1L, accountId = "u1", token = "tok-1", plaintextWorkspaceIds = setOf("ws-1"))

            // 1. Special-character IDs/sessions: SessionThumbnailFetcher's derived originalDiskKey must match
            // SessionImageUrls.original() / readCachedOriginalBytes() with zero key drift or extra network fetch.
            val encodedImage = TurnImage(
                id = "img/1 2",
                fileName = "shot.png",
                storageSessionId = "s/a b",
                width = 100,
                height = 100,
            )
            val thumbUrl = SessionImageUrls.thumbnail(
                workspaceId = "ws-1",
                sessionId = "ignored",
                image = encodedImage,
                workerBase = workerUrl.toString(),
            )
            val originalUrl = SessionImageUrls.original(
                workspaceId = "ws-1",
                sessionId = "ignored",
                image = encodedImage,
                workerBase = workerUrl.toString(),
            )
            val originalDiskKey = "u1:$originalUrl"
            val encodedReq = ImageRequest.Builder(context)
                .data(thumbUrl)
                .memoryCacheKey("u1:$thumbUrl")
                .diskCacheKey("u1:$thumbUrl")
                .build()

            server.enqueue(MockResponse().setResponseCode(502).setBody("resize failed"))
            server.enqueue(pngResponse())

            val firstResult = imageLoader.execute(encodedReq)
            assertTrue("Expected SuccessResult, got $firstResult", firstResult is SuccessResult)
            assertEquals(2, server.requestCount)
            assertEquals(
                "/api/workspaces/ws-1/session-images/s%2Fa%20b/img%2F1%202/thumbnail?width=768&fit=scale-down&quality=85",
                server.takeRequest().path,
            )
            assertEquals(
                "/api/workspaces/ws-1/session-images/s%2Fa%20b/img%2F1%202",
                server.takeRequest().path,
            )

            imageLoader.memoryCache?.clear()
            val diskReload = imageLoader.execute(encodedReq) as SuccessResult
            assertEquals(DataSource.DISK, diskReload.dataSource)
            assertEquals(2, server.requestCount)

            val cachedBytes = readCachedOriginalBytes(
                context = context,
                imageLoader = imageLoader,
                url = originalUrl,
                diskCacheKey = originalDiskKey,
            )
            assertArrayEquals(pngBytes, cachedBytes)
            assertEquals(2, server.requestCount)

            // 2. Transient network IOException on /thumbnail falls back to /original in the current fetch,
            // but does NOT mark SessionThumbnailFailureCache so retries still prefer /thumbnail first.
            val ioImage = TurnImage(id = "img-io", fileName = "io.png", storageSessionId = null, width = 100, height = 100)
            val ioThumbUrl = SessionImageUrls.thumbnail(
                workspaceId = "ws-1",
                sessionId = "s1",
                image = ioImage,
                workerBase = workerUrl.toString(),
            )
            val ioReq = ImageRequest.Builder(context)
                .data(ioThumbUrl)
                .memoryCacheKey("u1:$ioThumbUrl")
                .diskCacheKey("u1:$ioThumbUrl")
                .build()

            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            server.enqueue(MockResponse().setResponseCode(503).setBody("origin busy"))

            val ioFallbackErr = (imageLoader.execute(ioReq) as ErrorResult).throwable as HttpException
            assertEquals(503, ioFallbackErr.response.code)
            assertEquals(4, server.requestCount)
            assertEquals(
                "/api/workspaces/ws-1/session-images/s1/img-io/thumbnail?width=768&fit=scale-down&quality=85",
                server.takeRequest().path,
            )
            assertEquals("/api/workspaces/ws-1/session-images/s1/img-io", server.takeRequest().path)
            assertFalse(failureCache.isMarkedFailed("u1:$ioThumbUrl", nowMs))

            nowMs += 1_000L
            server.enqueue(pngResponse())
            val retryResult = imageLoader.execute(ioReq) as SuccessResult
            assertEquals(DataSource.NETWORK, retryResult.dataSource)
            assertEquals(5, server.requestCount)
            assertEquals(
                "/api/workspaces/ws-1/session-images/s1/img-io/thumbnail?width=768&fit=scale-down&quality=85",
                server.takeRequest().path,
            )
        } finally {
            imageLoader.shutdown()
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }
}
