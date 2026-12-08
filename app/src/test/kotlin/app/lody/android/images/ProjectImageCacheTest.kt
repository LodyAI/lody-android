package app.lody.android.images

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import coil3.annotation.ExperimentalCoilApi
import coil3.decode.BitmapFactoryDecoder
import coil3.decode.DataSource
import coil3.memory.MemoryCache
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.serviceLoaderEnabled
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Base64

@OptIn(ExperimentalCoilApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ProjectImageCacheTest {
    @Test
    fun identicalBytesReuseTheCachedEntryAndVersion() {
        val cache = ProjectImageCache()
        val first = cache.store("k", byteArrayOf(1, 2, 3))
        val second = cache.store("k", byteArrayOf(1, 2, 3))
        assertSame(first, second)
        assertEquals(1L, first.version)
        assertArrayEquals(byteArrayOf(1, 2, 3), second.bytes)
    }

    @Test
    fun changedBytesGetAFreshVersionForTheCoilMemoryKey() {
        val cache = ProjectImageCache()
        val first = cache.store("k", byteArrayOf(1))
        val second = cache.store("k", byteArrayOf(2))
        assertNotEquals(first.version, second.version)
        assertTrue(second.version > first.version)
        assertArrayEquals(byteArrayOf(2), second.bytes)
        assertEquals(second.version, cache.get("k")?.version)
    }

    @Test
    fun versionsStayMonotonicAfterEvictionSoAChangedFileNeverReusesAnOldKey() {
        val cache = ProjectImageCache(maxBytes = 4)
        val first = cache.store("a", ByteArray(4))
        cache.store("b", ByteArray(4))
        assertNull(cache.get("a"))
        val again = cache.store("a", ByteArray(4))
        assertTrue(again.version > first.version)
    }

    @Test
    fun evictsLeastRecentlyUsedAboveBudgetButKeepsTheNewest() {
        val cache = ProjectImageCache(maxBytes = 10)
        val a = cache.store("a", ByteArray(4))
        cache.store("b", ByteArray(4))
        assertEquals(a, cache.get("a"))
        val c = cache.store("c", ByteArray(4))
        assertEquals(a, cache.get("a"))
        assertNull(cache.get("b"))
        assertEquals(c, cache.get("c"))
    }

    @Test
    fun anImageLargerThanTheWholeBudgetStillPreviews() {
        val cache = ProjectImageCache(maxBytes = 1)
        val entry = cache.store("k", ByteArray(8))
        assertSame(entry, cache.get("k"))
    }

    @Test
    fun clearDropsEveryEntryAndKeepsNewVersionsMonotonicForCoilKeys() {
        val cache = ProjectImageCache()
        val first = cache.store("a", byteArrayOf(1))
        cache.store("b", byteArrayOf(2))
        cache.clear()
        assertNull(cache.get("a"))
        assertNull(cache.get("b"))
        val again = cache.store("a", byteArrayOf(1))
        assertTrue(again.version > first.version)
    }

    @Test
    fun keyPrefixSeparatesAccountWorkspaceSessionAndPath() {
        val one = ProjectImageCache.keyPrefix("account-1", "ws-1", "s-1")
        val otherAccount = ProjectImageCache.keyPrefix("account-2", "ws-1", "s-1")
        val otherWorkspace = ProjectImageCache.keyPrefix("account-1", "ws-2", "s-1")
        val otherSession = ProjectImageCache.keyPrefix("account-1", "ws-1", "s-2")
        val path = "/tmp/shot.png"
        assertEquals(
            setOf(one + path, otherAccount + path, otherWorkspace + path, otherSession + path).size,
            4,
        )
        // Identifiers split differently must not collide, which a bare ':' or '/' separator allows.
        assertNotEquals(
            ProjectImageCache.keyPrefix("a:b", "c", "d"),
            ProjectImageCache.keyPrefix("a", "b:c", "d"),
        )
    }

    @Test
    fun coilDecodesStoredBytesAndServesTheExplicitMemoryKey() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val imageLoader = ImageLoader.Builder(context)
            .serviceLoaderEnabled(false)
            .memoryCache { MemoryCache.Builder().maxSizeBytes(4L * 1024 * 1024).build() }
            .diskCache(null)
            .components {
                add(BitmapFactoryDecoder.Factory())
            }
            .build()
        try {
            val bytes = Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGP4z8DwHwAFAAH/iZk9HQAAAABJRU5ErkJggg==",
            )
            val cache = ProjectImageCache()
            val entry = cache.store(ProjectImageCache.keyPrefix("u1", "ws-1", "s1") + "/tmp/shot.png", bytes)
            val key = "project#${entry.version}"
            val request = ImageRequest.Builder(context)
                .data(entry.bytes)
                .memoryCacheKey(key)
                .diskCachePolicy(CachePolicy.DISABLED)
                .build()

            val first = imageLoader.execute(request)
            assertTrue("Expected a decoded image, got $first", first is SuccessResult)
            assertNotNull(imageLoader.memoryCache?.get(MemoryCache.Key(key)))

            val second = imageLoader.execute(request)
            assertTrue("Expected a memory cache hit, got $second", second is SuccessResult)
            assertEquals(DataSource.MEMORY_CACHE, (second as SuccessResult).dataSource)
        } finally {
            imageLoader.shutdown()
        }
    }
}
