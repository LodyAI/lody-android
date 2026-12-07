package app.lody.android.images

import coil3.annotation.ExperimentalCoilApi
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.network.CacheStrategy
import coil3.network.NetworkHeaders
import coil3.network.NetworkRequest
import coil3.network.cachecontrol.CacheControlCacheStrategy
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.network.okhttp.asNetworkClient
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * Phase 0 Spike: verifies runtime compatibility between `coil-network-okhttp:3.6.3`
 * (and `coil-network-cache-control` / `coil-gif`) and the pinned OkHttp `5.2.1` runtime.
 */
@OptIn(ExperimentalCoilApi::class)
class CoilOkHttpCompatibilityTest {
    private val pngHeader = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47,
        0x0D, 0x0A, 0x1A, 0x0A,
    )

    @Test
    fun okHttp5AsNetworkClientFetches200BinaryPayloadAndHeaders() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "image/png")
                .setHeader("Cache-Control", "max-age=60")
                .setHeader("ETag", "\"v1\"")
                .setBody(Buffer().write(pngHeader)),
        )
        server.start()
        try {
            val client = OkHttpClient.Builder().build()
            val networkClient = client.asNetworkClient()
            val request = NetworkRequest(
                url = server.url("/avatar.png").toString(),
                headers = NetworkHeaders.Builder().set("Accept", "image/*").build(),
            )

            var status = -1
            var contentType: String? = null
            var etag: String? = null
            lateinit var bytes: ByteArray

            networkClient.executeRequest(request) { response ->
                status = response.code
                contentType = response.headers["content-type"]
                etag = response.headers["etag"]
                val buffer = Buffer()
                response.body!!.writeTo(buffer)
                bytes = buffer.readByteArray()
            }

            assertEquals(200, status)
            assertEquals("image/png", contentType)
            assertEquals("\"v1\"", etag)
            assertArrayEquals(pngHeader, bytes)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun okHttp5AsNetworkClientHandles502AndRedirects() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(502).setBody("Failed to resize image"))
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .setHeader("Location", "/final.png"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .setHeader("Location", "/final.png"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "image/png")
                .setBody(Buffer().write(pngHeader)),
        )
        server.start()
        try {
            val noRedirectClient = OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
                .asNetworkClient()

            noRedirectClient.executeRequest(NetworkRequest(url = server.url("/thumb").toString())) { response ->
                assertEquals(502, response.code)
                val buffer = Buffer()
                response.body!!.writeTo(buffer)
                assertEquals("Failed to resize image", buffer.readUtf8())
            }

            noRedirectClient.executeRequest(NetworkRequest(url = server.url("/redirect-no").toString())) { response ->
                assertEquals(302, response.code)
                assertEquals("/final.png", response.headers["location"])
            }

            val followClient = OkHttpClient.Builder()
                .followRedirects(true)
                .followSslRedirects(false)
                .build()
                .asNetworkClient()

            followClient.executeRequest(NetworkRequest(url = server.url("/redirect-yes").toString())) { response ->
                assertEquals(200, response.code)
                val buffer = Buffer()
                response.body!!.writeTo(buffer)
                assertArrayEquals(pngHeader, buffer.readByteArray())
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun fetcherFactoryCacheStrategyAndGifFactoriesResolveCleanly() {
        val client = OkHttpClient.Builder().build()
        val strategy = CacheControlCacheStrategy()
        val factory = OkHttpNetworkFetcherFactory(
            callFactory = { client },
            cacheStrategy = { strategy },
        )
        assertNotNull(factory)
        assertNotNull(AnimatedImageDecoder.Factory())
        assertNotNull(GifDecoder.Factory())
    }
}
