package app.lody.android.images

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import app.lody.android.BackendEnvironment
import app.lody.android.auth.AccountController
import app.lody.android.auth.AuthSnapshot
import app.lody.android.chat.SessionAttachmentUploads
import app.lody.android.chat.SessionVideoCache
import app.lody.android.chat.scaleDownVideoBitmap
import app.lody.android.chat.shouldFallbackToOriginal
import app.lody.android.runtime.TurnImage
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.Uri
import coil3.annotation.ExperimentalCoilApi
import coil3.asImage
import coil3.compose.LocalPlatformContext
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.disk.DiskCache
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.fetch.SourceFetchResult
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.key.Keyer
import coil3.network.CacheStrategy
import coil3.network.HttpException
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.network.cachecontrol.CacheControlCacheStrategy
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.SuccessResult
import coil3.serviceLoaderEnabled
import coil3.size.Size
import coil3.toBitmap
import coil3.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.FileSystem
import okio.ForwardingSource
import okio.Path.Companion.toOkioPath
import okio.buffer
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

internal const val MAX_IMAGE_BYTES = 32L * 1024 * 1024
internal const val SESSION_THUMBNAIL_WIDTH = 768

/**
 * Permanent guard or auth-fence failure during image transport; subclasses [IOException] so
 * OkHttp interceptor contracts hold while marking [readRetryable] = false for bounded Media backoff.
 */
internal class PermanentImageFetchException(val code: String) :
    IOException(code), app.lody.android.runtime.RetryableReadFailure {
    override val readRetryable: Boolean = false
}

/** CompositionLocal DI seam allowing offline probes/tests to supply an isolated [ImageLoader]. */
internal val LocalLodyImageLoader = staticCompositionLocalOf<ImageLoader?> { null }

@Composable
internal fun lodyImageLoader(): ImageLoader =
    LocalLodyImageLoader.current ?: SingletonImageLoader.get(LocalPlatformContext.current)

/**
 * URL builder and strict structural classifier for authenticated Worker session-images endpoints.
 */
internal object SessionImageUrls {
    fun original(
        workspaceId: String,
        sessionId: String,
        image: TurnImage,
        workerBase: String = BackendEnvironment.worker,
    ): String {
        val seg = SessionAttachmentUploads::segment
        val base = workerBase.trimEnd('/')
        val resolvedSession = image.storageSessionId ?: sessionId
        return "$base/api/workspaces/${seg(workspaceId)}/session-images/${seg(resolvedSession)}/${seg(image.id)}"
    }

    fun thumbnail(
        workspaceId: String,
        sessionId: String,
        image: TurnImage,
        width: Int = SESSION_THUMBNAIL_WIDTH,
        workerBase: String = BackendEnvironment.worker,
    ): String = "${original(workspaceId, sessionId, image, workerBase)}/thumbnail?width=$width&fit=scale-down&quality=85"

    fun parseAuthenticatedWorkspaceId(
        url: HttpUrl,
        workerUrl: HttpUrl = BackendEnvironment.worker.toHttpUrl(),
    ): String? {
        if (!matchesSessionImagePath(url, workerUrl)) return null
        val prefixCount = workerUrl.encodedPathSegments.count { it.isNotEmpty() }
        return url.pathSegments[prefixCount + 2]
    }

    fun isAuthenticatedLodyImage(
        url: HttpUrl,
        workerUrl: HttpUrl = BackendEnvironment.worker.toHttpUrl(),
    ): Boolean = matchesSessionImagePath(url, workerUrl)

    fun extractSessionImageId(
        url: HttpUrl,
        workerUrl: HttpUrl = BackendEnvironment.worker.toHttpUrl(),
    ): String? {
        if (!matchesSessionImagePath(url, workerUrl)) return null
        val prefixCount = workerUrl.encodedPathSegments.count { it.isNotEmpty() }
        return url.pathSegments[prefixCount + 5]
    }

    /** Strips `/thumbnail?...` from an authenticated session thumbnail URL to recover its original URL. */
    fun originalFromThumbnail(
        url: HttpUrl,
        workerUrl: HttpUrl = BackendEnvironment.worker.toHttpUrl(),
    ): HttpUrl? {
        if (!matchesSessionImagePath(url, workerUrl)) return null
        val prefixCount = workerUrl.encodedPathSegments.count { it.isNotEmpty() }
        if (url.encodedPathSegments.size != prefixCount + 7 || url.encodedPathSegments[prefixCount + 6] != "thumbnail") {
            return null
        }
        return url.newBuilder()
            .removePathSegment(url.pathSize - 1)
            .query(null)
            .fragment(null)
            .build()
    }

    private fun matchesSessionImagePath(url: HttpUrl, workerUrl: HttpUrl): Boolean {
        if (url.scheme != workerUrl.scheme) return false
        if (!url.host.equals(workerUrl.host, ignoreCase = true)) return false
        if (url.port != workerUrl.port) return false
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return false

        val prefix = workerUrl.encodedPathSegments.filter { it.isNotEmpty() }
        val encoded = url.encodedPathSegments
        val decoded = url.pathSegments
        if (encoded.size != decoded.size) return false

        val isOriginal = encoded.size == prefix.size + 6
        val isThumbnail = encoded.size == prefix.size + 7 && encoded[prefix.size + 6] == "thumbnail"
        if (!isOriginal && !isThumbnail) return false

        for (i in prefix.indices) {
            if (encoded[i] != prefix[i]) return false
        }
        if (encoded[prefix.size] != "api") return false
        if (encoded[prefix.size + 1] != "workspaces") return false
        if (encoded[prefix.size + 3] != "session-images") return false

        val wsIdx = prefix.size + 2
        val sessionIdx = prefix.size + 4
        val imageIdx = prefix.size + 5
        return validSegment(encoded[wsIdx], decoded[wsIdx]) &&
            validSegment(encoded[sessionIdx], decoded[sessionIdx]) &&
            validSegment(encoded[imageIdx], decoded[imageIdx])
    }

    private fun validSegment(encoded: String, decoded: String): Boolean {
        if (encoded.isEmpty() || decoded.isBlank()) return false
        if (decoded == "." || decoded == "..") return false
        if (encoded.equals("%2e", ignoreCase = true) || encoded.equals("%2e%2e", ignoreCase = true)) return false
        return true
    }
}

/**
 * Enforces a fail-closed [maxBytes] ceiling on [Response.body], throwing [IOException] rather than
 * truncating so partial payloads never reach Coil decoders or disk cache.
 */
internal fun limitResponseBytes(
    response: Response,
    maxBytes: Long = MAX_IMAGE_BYTES,
    verifyDuringRead: (() -> Boolean)? = null,
): Response {
    val body = response.body
    if (body.contentLength() > maxBytes) {
        response.close()
        throw PermanentImageFetchException("image_too_large")
    }
    return response.newBuilder()
        .body(LimitedResponseBody(body, maxBytes, verifyDuringRead))
        .build()
}

private class LimitedResponseBody(
    private val delegate: ResponseBody,
    private val maxBytes: Long,
    private val verifyDuringRead: (() -> Boolean)?,
) : ResponseBody() {
    private var cachedSource: BufferedSource? = null

    override fun contentType(): MediaType? = delegate.contentType()

    override fun contentLength(): Long = delegate.contentLength()

    override fun close() = delegate.close()

    override fun source(): BufferedSource {
        cachedSource?.let { return it }
        val bounded = object : ForwardingSource(delegate.source()) {
            private var totalRead = 0L

            override fun read(sink: Buffer, byteCount: Long): Long {
                if (verifyDuringRead != null && !verifyDuringRead()) {
                    throw PermanentImageFetchException("account_changed")
                }
                val bytesRead = super.read(sink, byteCount)
                if (bytesRead > 0L) {
                    totalRead += bytesRead
                    if (totalRead > maxBytes) {
                        throw PermanentImageFetchException("image_too_large")
                    }
                } else if (bytesRead == -1L && verifyDuringRead != null && !verifyDuringRead()) {
                    throw PermanentImageFetchException("account_changed")
                }
                return bytesRead
            }
        }.buffer()
        cachedSource = bounded
        return bounded
    }
}

/**
 * Network-level guard for public avatars & repo icons: runs on initial request and every redirect hop.
 * Enforces HTTPS, no URL userInfo, no cookies/Authorization headers, and fail-closed [maxBytes] cap.
 */
internal class PublicImageGuardInterceptor(
    private val maxBytes: Long = MAX_IMAGE_BYTES,
    private val requireHttps: Boolean = true,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (requireHttps && !request.url.isHttps) {
            throw PermanentImageFetchException("non_https_public_image")
        }
        if (request.url.username.isNotEmpty() || request.url.password.isNotEmpty()) {
            throw PermanentImageFetchException("userinfo_not_allowed")
        }
        val sanitized = request.newBuilder()
            .removeHeader("Authorization")
            .removeHeader("Cookie")
            .apply {
                if (request.header("Accept") == null) {
                    header("Accept", "image/*,*/*")
                }
            }
            .build()
        val response = chain.proceed(sanitized)
        return limitResponseBytes(response, maxBytes)
    }
}

/**
 * Authenticates Worker `session-images` requests using [AccountController]'s atomic verified snapshot,
 * verifying account epoch & workspace plaintext mode before, after, and throughout body streaming.
 */
internal class SessionAuthInterceptor(
    private val snapshotProvider: () -> AuthSnapshot?,
    private val workerUrl: HttpUrl = BackendEnvironment.worker.toHttpUrl(),
    private val maxBytes: Long = MAX_IMAGE_BYTES,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val workspaceId = SessionImageUrls.parseAuthenticatedWorkspaceId(original.url, workerUrl)
            ?: throw PermanentImageFetchException("invalid_session_image_url")
        val before = snapshotProvider() ?: throw PermanentImageFetchException("account_unverified")
        if (workspaceId !in before.plaintextWorkspaceIds) {
            throw PermanentImageFetchException("workspace_not_plaintext")
        }

        val authed = original.newBuilder()
            .header("Authorization", "Bearer ${before.token}")
            .header("Accept", "image/*,*/*")
            .removeHeader("Cookie")
            .build()

        val response = chain.proceed(authed)
        fun sessionStillValid(): Boolean {
            val after = snapshotProvider() ?: return false
            return after.epoch == before.epoch &&
                after.accountId == before.accountId &&
                after.token == before.token &&
                workspaceId in after.plaintextWorkspaceIds
        }

        if (!sessionStillValid()) {
            response.close()
            throw PermanentImageFetchException("account_changed")
        }
        if (response.isRedirect) {
            response.close()
            throw PermanentImageFetchException("redirect_not_allowed")
        }
        return limitResponseBytes(response, maxBytes, verifyDuringRead = ::sessionStillValid)
    }
}

/**
 * Routes public image caching through RFC-compliant HTTP headers ([CacheControlCacheStrategy]) while
 * guarding authenticated session image cache reads/writes against unverified or non-plaintext states.
 */
@OptIn(ExperimentalCoilApi::class)
internal class LodyImageCacheStrategy(
    private val snapshotProvider: () -> AuthSnapshot?,
    private val workerUrl: HttpUrl = BackendEnvironment.worker.toHttpUrl(),
    private val publicStrategy: CacheStrategy = CacheControlCacheStrategy(),
) : CacheStrategy {
    override suspend fun read(
        cacheResponse: NetworkResponse,
        networkRequest: NetworkRequest,
        options: Options,
    ): CacheStrategy.ReadResult {
        val workspaceId = networkRequest.url.toHttpUrlOrNull()
            ?.let { SessionImageUrls.parseAuthenticatedWorkspaceId(it, workerUrl) }
            ?: return publicStrategy.read(cacheResponse, networkRequest, options)

        val session = snapshotProvider()
        if (session == null || workspaceId !in session.plaintextWorkspaceIds) {
            // Fall through to network (which SessionAuthInterceptor rejects fail-closed) instead of serving cache.
            return CacheStrategy.ReadResult(networkRequest)
        }
        return CacheStrategy.ReadResult(cacheResponse)
    }

    override suspend fun write(
        cacheResponse: NetworkResponse?,
        networkRequest: NetworkRequest,
        networkResponse: NetworkResponse,
        options: Options,
    ): CacheStrategy.WriteResult {
        val workspaceId = networkRequest.url.toHttpUrlOrNull()
            ?.let { SessionImageUrls.parseAuthenticatedWorkspaceId(it, workerUrl) }
            ?: return publicStrategy.write(cacheResponse, networkRequest, networkResponse, options)

        val session = snapshotProvider()
        if (session == null || workspaceId !in session.plaintextWorkspaceIds || networkResponse.code !in 200..299) {
            return CacheStrategy.WriteResult.DISABLED
        }
        return CacheStrategy.WriteResult(networkResponse)
    }
}

/**
 * Bounded, TTL-scoped memory of `/thumbnail` URLs that already returned a fallback-eligible HTTP
 * error (such as 502/5xx) and fell back to original, so subsequent media-backoff retries skip
 * repeating the failing thumbnail endpoint (no 2x retry load) without suppressing thumbnails on
 * transient network [IOException]s.
 */
internal class SessionThumbnailFailureCache(
    private val maxEntries: Int = 256,
    private val ttlMs: Long = 5 * 60_000L,
) {
    private val entries = LinkedHashMap<String, Long>(16, 0.75f, true)

    @Synchronized
    fun isMarkedFailed(key: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val timestamp = entries[key] ?: return false
        if (nowMs - timestamp >= ttlMs) {
            entries.remove(key)
            return false
        }
        return true
    }

    @Synchronized
    fun markFailed(key: String, nowMs: Long = System.currentTimeMillis()) {
        entries[key] = nowMs
        if (entries.size > maxEntries) {
            val iterator = entries.entries.iterator()
            while (entries.size > maxEntries && iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            }
        }
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }
}

/**
 * Handles authenticated Worker `/thumbnail` requests cleanly inside Coil's pipeline:
 * 1. Reuses an already cached thumbnail disk entry when present;
 * 2. Otherwise reuses the cached original disk entry directly with zero network traffic;
 * 3. Otherwise fetches `/thumbnail` and transparently falls back to original (persisting under
 *    `originalDiskKey`) on recoverable thumbnail errors such as HTTP 502.
 */
internal class SessionThumbnailFetcher private constructor(
    private val thumbUri: Uri,
    private val thumbHttpUrl: HttpUrl,
    private val originalHttpUrl: HttpUrl,
    private val options: Options,
    private val imageLoader: ImageLoader,
    private val networkFetcherFactory: Fetcher.Factory<Uri>,
    private val snapshotProvider: () -> AuthSnapshot?,
    private val workerUrl: HttpUrl,
    private val failedThumbnails: SessionThumbnailFailureCache,
    private val clock: () -> Long,
) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        val workspaceId = SessionImageUrls.parseAuthenticatedWorkspaceId(thumbHttpUrl, workerUrl)
            ?: throw PermanentImageFetchException("invalid_session_image_url")
        val snapshot = snapshotProvider() ?: throw PermanentImageFetchException("account_unverified")
        if (workspaceId !in snapshot.plaintextWorkspaceIds) {
            throw PermanentImageFetchException("workspace_not_plaintext")
        }

        val thumbKey = "${snapshot.accountId}:$thumbUri"
        if (options.diskCacheKey != null && options.diskCacheKey != thumbKey) {
            throw PermanentImageFetchException("account_changed")
        }

        val originalUrlString = originalHttpUrl.toString()
        val originalDiskKey = "${snapshot.accountId}:$originalUrlString"
        val diskCache = imageLoader.diskCache
        if (options.diskCachePolicy.readEnabled && diskCache != null) {
            val hasThumbSnapshot = diskCache.openSnapshot(thumbKey)?.use { true } == true
            if (hasThumbSnapshot) {
                return delegateFetch(thumbUri, options.copy(diskCacheKey = thumbKey))
            }
            val originalSnapshot = diskCache.openSnapshot(originalDiskKey)
            if (originalSnapshot != null) {
                val after = snapshotProvider()
                if (after == null ||
                    after.epoch != snapshot.epoch ||
                    after.accountId != snapshot.accountId ||
                    workspaceId !in after.plaintextWorkspaceIds
                ) {
                    originalSnapshot.close()
                    throw PermanentImageFetchException("account_changed")
                }
                val size = diskCache.fileSystem.metadataOrNull(originalSnapshot.data)?.size ?: 0L
                if (size in 1L..MAX_IMAGE_BYTES) {
                    return SourceFetchResult(
                        source = ImageSource(
                            file = originalSnapshot.data,
                            fileSystem = diskCache.fileSystem,
                            diskCacheKey = originalDiskKey,
                            closeable = originalSnapshot,
                        ),
                        mimeType = null,
                        dataSource = DataSource.DISK,
                    )
                }
                originalSnapshot.close()
            }
        }

        val originalUri = originalUrlString.toUri()
        val originalOptions = options.copy(diskCacheKey = originalDiskKey)
        if (failedThumbnails.isMarkedFailed(thumbKey, clock())) {
            return delegateFetch(originalUri, originalOptions)
        }

        return try {
            delegateFetch(thumbUri, options.copy(diskCacheKey = thumbKey))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Error) {
            throw error
        } catch (error: Exception) {
            if (!shouldFallbackToOriginal(error)) throw error
            if (error is HttpException) {
                failedThumbnails.markFailed(thumbKey, clock())
            }
            delegateFetch(originalUri, originalOptions)
        }
    }

    private suspend fun delegateFetch(uri: Uri, fetchOptions: Options): FetchResult? =
        networkFetcherFactory.create(uri, fetchOptions, imageLoader)?.fetch()

    class Factory(
        private val networkFetcherFactory: Fetcher.Factory<Uri>,
        private val snapshotProvider: () -> AuthSnapshot?,
        private val workerUrl: HttpUrl = BackendEnvironment.worker.toHttpUrl(),
        private val failedThumbnails: SessionThumbnailFailureCache = SessionThumbnailFailureCache(),
        private val clock: () -> Long = System::currentTimeMillis,
    ) : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            val thumbHttpUrl = data.toString().toHttpUrlOrNull() ?: return null
            val originalHttpUrl = SessionImageUrls.originalFromThumbnail(thumbHttpUrl, workerUrl) ?: return null
            return SessionThumbnailFetcher(
                thumbUri = data,
                thumbHttpUrl = thumbHttpUrl,
                originalHttpUrl = originalHttpUrl,
                options = options,
                imageLoader = imageLoader,
                networkFetcherFactory = networkFetcherFactory,
                snapshotProvider = snapshotProvider,
                workerUrl = workerUrl,
                failedThumbnails = failedThumbnails,
                clock = clock,
            )
        }
    }
}

/**
 * Coil model for encrypted session images (`lody-encrypted-attachment-v1`).
 * Never enters `SessionAuthInterceptor` or `ImageLoader.diskCache`.
 */
internal data class EncryptedSessionImageRequest(
    val workspaceId: String,
    val sessionId: String,
    val image: TurnImage,
)

/**
 * In-memory AES-256-GCM decrypting fetcher for `.e2ee` session images.
 * Decrypted bytes stay strictly in RAM (`diskCacheKey = null`, `CachePolicy.DISABLED` on disk)
 * and fail closed whenever workspace mode is not `E2EE` or the workspace is locked.
 */
internal class EncryptedSessionImageFetcher(
    private val request: EncryptedSessionImageRequest,
    private val options: Options,
    private val workspaceMode: (String) -> app.lody.android.auth.WorkspaceContentMode,
    private val pins: app.lody.android.auth.WorkspaceModePins?,
    private val e2eeReady: (String) -> Boolean,
    private val attachmentTokenProvider: suspend (workspaceId: String, forceRefresh: Boolean) -> String?,
    private val encryptedHttp: app.lody.android.e2ee.EncryptedAttachmentHttp,
) : Fetcher {
    override suspend fun fetch(): FetchResult {
        if (options.diskCachePolicy.writeEnabled || options.diskCacheKey != null) {
            throw PermanentImageFetchException("e2ee_disk_cache_forbidden")
        }
        val mode = workspaceMode(request.workspaceId)
        if (mode != app.lody.android.auth.WorkspaceContentMode.E2EE) {
            throw PermanentImageFetchException("workspace_not_e2ee")
        }
        if (!e2eeReady(request.workspaceId)) {
            throw PermanentImageFetchException("e2ee_locked")
        }
        val manifest = request.image.encryption
            ?: throw PermanentImageFetchException("e2ee_missing_manifest")
        if (manifest.kind != app.lody.android.e2ee.E2eeAttachmentManifest.Kind.IMAGE) {
            throw PermanentImageFetchException("e2ee_invalid_image_kind")
        }
        val storageSession = request.image.storageSessionId ?: request.sessionId
        val plaintext = try {
            encryptedHttp.downloadEncryptedBytes(
                workspaceId = request.workspaceId,
                sessionId = storageSession,
                manifest = manifest,
                pins = pins,
                tokenProvider = { forceRefresh -> attachmentTokenProvider(request.workspaceId, forceRefresh) },
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: app.lody.android.e2ee.E2eeAttachmentException) {
            if (!error.readRetryable) {
                throw PermanentImageFetchException(error.code)
            }
            throw error
        }
        val buffer = Buffer()
        try {
            buffer.write(plaintext)
        } finally {
            plaintext.fill(0)
        }
        return SourceFetchResult(
            source = ImageSource(
                source = buffer,
                fileSystem = FileSystem.SYSTEM,
                metadata = null,
            ),
            mimeType = manifest.mimeType,
            dataSource = DataSource.NETWORK,
        )
    }

    class Factory(
        private val workspaceMode: (String) -> app.lody.android.auth.WorkspaceContentMode,
        private val pins: app.lody.android.auth.WorkspaceModePins?,
        private val e2eeReady: (String) -> Boolean,
        private val attachmentTokenProvider: suspend (workspaceId: String, forceRefresh: Boolean) -> String?,
        private val encryptedHttp: app.lody.android.e2ee.EncryptedAttachmentHttp = app.lody.android.e2ee.EncryptedAttachmentHttp(),
    ) : Fetcher.Factory<EncryptedSessionImageRequest> {
        override fun create(
            data: EncryptedSessionImageRequest,
            options: Options,
            imageLoader: ImageLoader,
        ): Fetcher = EncryptedSessionImageFetcher(
            request = data,
            options = options,
            workspaceMode = workspaceMode,
            pins = pins,
            e2eeReady = e2eeReady,
            attachmentTokenProvider = attachmentTokenProvider,
            encryptedHttp = encryptedHttp,
        )
    }
}

private val appThumbnailFailures = SessionThumbnailFailureCache()

@OptIn(ExperimentalCoilApi::class)
internal fun createLodyImageLoader(
    context: Context,
    account: AccountController,
    workspaceModePins: app.lody.android.auth.WorkspaceModePins? = null,
    e2eeStore: app.lody.android.e2ee.E2eeSessionStore? = null,
    encryptedHttp: app.lody.android.e2ee.EncryptedAttachmentHttp = app.lody.android.e2ee.EncryptedAttachmentHttp(),
): ImageLoader {
    val appContext = context.applicationContext
    val workerUrl = BackendEnvironment.worker.toHttpUrl()

    val baseClient = OkHttpClient.Builder()
        .cookieJar(CookieJar.NO_COOKIES)
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    val publicClient = baseClient.newBuilder()
        .followRedirects(true)
        .followSslRedirects(false)
        .addNetworkInterceptor(PublicImageGuardInterceptor(maxBytes = MAX_IMAGE_BYTES))
        .build()

    val authenticatedClient = baseClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor(SessionAuthInterceptor(account::authSnapshot, workerUrl, maxBytes = MAX_IMAGE_BYTES))
        .build()

    val callFactory = Call.Factory { request ->
        if (SessionImageUrls.isAuthenticatedLodyImage(request.url, workerUrl)) {
            authenticatedClient.newCall(request)
        } else {
            publicClient.newCall(request)
        }
    }

    val networkFetcherFactory = OkHttpNetworkFetcherFactory(
        callFactory = { callFactory },
        cacheStrategy = { LodyImageCacheStrategy(account::authSnapshot, workerUrl) },
    )

    val resolvedMode: (String) -> app.lody.android.auth.WorkspaceContentMode = { workspaceId ->
        workspaceModePins?.mode(workspaceId)
            ?: account.state.value.account?.workspaces?.firstOrNull { it.id == workspaceId }?.contentMode
            ?: app.lody.android.auth.WorkspaceContentMode.UNKNOWN
    }

    return ImageLoader.Builder(appContext)
        .serviceLoaderEnabled(false)
        .components {
            add(LocalVideoCoverKeyer())
            add(LocalVideoFrameFetcher.Factory(appContext))
            add(CachedVideoCoverKeyer())
            add(CachedVideoFrameFetcher.Factory(appContext))
            add(
                EncryptedSessionImageFetcher.Factory(
                    workspaceMode = resolvedMode,
                    pins = workspaceModePins,
                    e2eeReady = { wsId -> e2eeStore?.isReady(wsId) == true },
                    attachmentTokenProvider = { wsId, forceRefresh ->
                        e2eeStore?.resolveAttachmentToken(wsId, forceRefresh = forceRefresh)
                    },
                    encryptedHttp = encryptedHttp,
                ),
            )
            add(
                SessionThumbnailFetcher.Factory(
                    networkFetcherFactory = networkFetcherFactory,
                    snapshotProvider = account::authSnapshot,
                    workerUrl = workerUrl,
                    failedThumbnails = appThumbnailFailures,
                )
            )
            add(networkFetcherFactory)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                add(AnimatedImageDecoder.Factory())
            } else {
                add(GifDecoder.Factory())
            }
        }
        .diskCache {
            DiskCache.Builder()
                .directory(appContext.cacheDir.resolve("images" + BackendEnvironment.storageSuffix).toOkioPath())
                .build()
        }
        .build()
}

private val imageCacheClearMutex = Mutex()

internal suspend fun clearLodyImageCaches(context: Context) {
    val appContext = context.applicationContext
    imageCacheClearMutex.withLock {
        appThumbnailFailures.clear()
        LocalVideoDurationCache.clear()
        SessionVideoCache.clear(appContext)
        withContext(Dispatchers.IO) {
            ProjectImageCache.shared.clear()
            val loader = SingletonImageLoader.get(appContext)
            loader.memoryCache?.clear()
            loader.diskCache?.clear()
        }
    }
}

internal data class LocalVideoCoverRequest(
    val uri: android.net.Uri,
    val maxSide: Int = 384,
)

/** Bounded duration-only cache (no Bitmaps) populated by [LocalVideoFrameFetcher]. */
internal object LocalVideoDurationCache {
    internal const val MAX_ENTRIES = 64

    private val lock = Any()
    private val map = object : LinkedHashMap<String, Long>(MAX_ENTRIES, 0.75f, /* accessOrder = */ true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean =
            size > MAX_ENTRIES
    }

    fun get(uri: String): Long? = synchronized(lock) { map[uri] }

    fun put(uri: String, durationMs: Long) {
        synchronized(lock) {
            map[uri] = durationMs
        }
    }

    fun clear() {
        synchronized(lock) { map.clear() }
    }

    fun size(): Int = synchronized(lock) { map.size }
}

internal class LocalVideoCoverKeyer : Keyer<LocalVideoCoverRequest> {
    override fun key(data: LocalVideoCoverRequest, options: Options): String =
        "local-video-cover:${data.uri}@${data.maxSide}"
}

internal class LocalVideoFrameFetcher(
    private val appContext: Context,
    private val data: LocalVideoCoverRequest,
    private val options: Options,
) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        if (options.diskCachePolicy.writeEnabled) {
            throw IllegalStateException("LocalVideoFrameFetcher requires diskCachePolicy.writeEnabled == false")
        }
        return withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(appContext, data.uri)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
                    ?.takeIf { it > 0L }
                    ?.let { LocalVideoDurationCache.put(data.uri.toString(), it) }
                val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, data.maxSide, data.maxSide)
                        ?: retriever.getScaledFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, data.maxSide, data.maxSide)
                } else {
                    val full = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: retriever.getFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    if (full == null) null
                    else scaleDownVideoBitmap(full, data.maxSide)?.also { if (it !== full) full.recycle() }
                }
                frame?.let {
                    ImageFetchResult(
                        image = it.asImage(),
                        isSampled = true,
                        dataSource = DataSource.DISK,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { retriever.release() }
            }
        }
    }

    class Factory(private val appContext: Context) : Fetcher.Factory<LocalVideoCoverRequest> {
        override fun create(data: LocalVideoCoverRequest, options: Options, imageLoader: ImageLoader): Fetcher =
            LocalVideoFrameFetcher(appContext, data, options)
    }
}

internal data class CachedVideoCoverRequest(
    val cacheKey: String,
    val maxSide: Int = 384,
)

internal data class E2eeMemoryVideoCoverRequest(
    val memoryKey: String,
)

internal class CachedVideoCoverKeyer : Keyer<CachedVideoCoverRequest> {
    override fun key(data: CachedVideoCoverRequest, options: Options): String =
        "cached-video-cover:${data.cacheKey}@${data.maxSide}"
}

/**
 * Zero-network fetcher that decodes a cover frame and duration from an already-cached plaintext
 * video in [SessionVideoCache]. Returns `null` on cache miss.
 */
@OptIn(ExperimentalCoilApi::class)
internal class CachedVideoFrameFetcher(
    private val appContext: Context,
    private val data: CachedVideoCoverRequest,
    private val options: Options,
) : Fetcher {
    override suspend fun fetch(): FetchResult? {
        if (options.diskCachePolicy.writeEnabled) {
            throw IllegalStateException("CachedVideoFrameFetcher requires diskCachePolicy.writeEnabled == false")
        }
        return withContext(Dispatchers.IO) {
        SessionVideoCache.openSnapshot(appContext, data.cacheKey)?.use { snapshot ->
            val file = snapshot.data.toFile()
            if (!file.isFile || file.length() <= 0L) return@withContext null
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(file.absolutePath)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
                    ?.takeIf { it > 0L }
                    ?.let { LocalVideoDurationCache.put(data.cacheKey, it) }
                val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, data.maxSide, data.maxSide)
                        ?: retriever.getScaledFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, data.maxSide, data.maxSide)
                } else {
                    val full = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: retriever.getFrameAtTime(-1L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    if (full == null) null
                    else scaleDownVideoBitmap(full, data.maxSide)?.also { if (it !== full) full.recycle() }
                }
                frame?.let {
                    ImageFetchResult(
                        image = it.asImage(),
                        isSampled = true,
                        dataSource = DataSource.DISK,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { retriever.release() }
            }
        }
        }
    }

    class Factory(private val appContext: Context) : Fetcher.Factory<CachedVideoCoverRequest> {
        override fun create(data: CachedVideoCoverRequest, options: Options, imageLoader: ImageLoader): Fetcher =
            CachedVideoFrameFetcher(appContext, data, options)
    }
}

/**
 * Returns raw original encoded bytes for Copy/Save/Share from [ImageLoader.diskCache] on hit, or
 * executes a bounded Coil fetch (populating [diskCacheKey] without keeping an uncompressed full
 * bitmap in RAM) on miss. Falls back to PNG-encoding an in-memory [ImageLoader] result when
 * [imageLoader] has no disk cache (such as the offline debug probe loader).
 */
internal suspend fun readCachedOriginalBytes(
    context: Context,
    imageLoader: ImageLoader,
    url: String,
    diskCacheKey: String,
): ByteArray? {
    suspend fun readSnapshot(): ByteArray? = withContext(Dispatchers.IO) {
        imageLoader.diskCache?.openSnapshot(diskCacheKey)?.use { snapshot ->
            val file = snapshot.data.toFile()
            if (!file.isFile || file.length() <= 0L || file.length() > MAX_IMAGE_BYTES) null
            else file.readBytes()
        }
    }

    if (imageLoader.diskCache != null) {
        readSnapshot()?.let { return it }
        val request = ImageRequest.Builder(context.applicationContext)
            .data(url)
            .diskCacheKey(diskCacheKey)
            .size(64, 64)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .build()
        val result = imageLoader.execute(request)
        if (result !is SuccessResult) return null
        return readSnapshot()
    }

    val request = ImageRequest.Builder(context.applicationContext)
        .data(url)
        .size(Size.ORIGINAL)
        .memoryCachePolicy(CachePolicy.DISABLED)
        .build()
    val result = imageLoader.execute(request)
    if (result !is SuccessResult) return null
    return withContext(Dispatchers.Default) {
        val bitmap = result.image.toBitmap()
        ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
    }
}
