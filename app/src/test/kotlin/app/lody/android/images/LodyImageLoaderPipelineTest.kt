package app.lody.android.images

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.lody.android.auth.AuthSnapshot
import app.lody.android.chat.ImageLoadErrorAction
import app.lody.android.chat.isRetryableImageError
import app.lody.android.chat.nextImageErrorAction
import app.lody.android.chat.shouldFallbackToOriginal
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.network.HttpException
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.serviceLoaderEnabled
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
            assertEquals(ImageLoadErrorAction.Fail(retryable = false), nextImageErrorAction(unverifiedErr, usingOriginal = false, retryAttempt = 0))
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
            assertEquals(ImageLoadErrorAction.Fail(retryable = false), nextImageErrorAction(redirectErr, usingOriginal = false, retryAttempt = 0))

            // 3. Authenticated oversized body triggers fail-closed image_too_large.
            server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(ByteArray(128) { 1 })))
            val tooLarge = imageLoader.execute(ImageRequest.Builder(context).data(authOriginalUrl).build()) as ErrorResult
            val tooLargeErr = tooLarge.throwable
            assertTrue("Expected PermanentImageFetchException, got $tooLargeErr", tooLargeErr is PermanentImageFetchException)
            assertEquals("image_too_large", (tooLargeErr as PermanentImageFetchException).code)
            assertFalse(tooLargeErr.readRetryable)
            assertFalse(isRetryableImageError(tooLargeErr))
            assertFalse(shouldFallbackToOriginal(tooLargeErr))
            assertEquals(ImageLoadErrorAction.Fail(retryable = false), nextImageErrorAction(tooLargeErr, usingOriginal = false, retryAttempt = 0))

            // 4. Authenticated HTTP 502 surfaces HttpException(502) and immediately falls back to original.
            server.enqueue(MockResponse().setResponseCode(502).setBody("Failed to resize image"))
            val err502 = imageLoader.execute(ImageRequest.Builder(context).data(authThumbUrl).build()) as ErrorResult
            val http502 = err502.throwable
            assertTrue("Expected HttpException, got $http502", http502 is HttpException)
            assertEquals(502, (http502 as HttpException).response.code)
            assertTrue(shouldFallbackToOriginal(http502))
            assertEquals(ImageLoadErrorAction.FallbackToOriginal, nextImageErrorAction(http502, usingOriginal = false, retryAttempt = 0))

            // 5. Authenticated HTTP 404 surfaces HttpException(404) and stops immediately without fallback or retry.
            server.enqueue(MockResponse().setResponseCode(404))
            val err404 = imageLoader.execute(ImageRequest.Builder(context).data(authThumbUrl).build()) as ErrorResult
            val http404 = err404.throwable
            assertTrue("Expected HttpException, got $http404", http404 is HttpException)
            assertEquals(404, (http404 as HttpException).response.code)
            assertFalse(shouldFallbackToOriginal(http404))
            assertFalse(isRetryableImageError(http404))
            assertEquals(ImageLoadErrorAction.Fail(retryable = false), nextImageErrorAction(http404, usingOriginal = false, retryAttempt = 0))
        } finally {
            imageLoader.shutdown()
            server.shutdown()
        }
    }
}
