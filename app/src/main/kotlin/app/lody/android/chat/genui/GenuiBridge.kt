package app.lody.android.chat.genui

import android.content.Context
import app.lody.android.chat.BoundedLruCache
import com.dokar.quickjs.QuickJs
import java.io.Closeable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/**
 * Runs Lody's `@lody/genui` runtime (bundled as `markdown/GenuiRender.js`) inside one
 * process-wide QuickJS engine (no host bindings or network). Model code is parsed into an AST
 * and interpreted under budget with frozen JS builtins.
 *
 * Also maintains a bounded in-memory snapshot cache keyed by `surfaceId` so LazyColumn recycling
 * redraws previously mounted interactive surfaces synchronously on frame 1 with their current state.
 */
internal class GenuiBridge(private val loadScript: () -> String) : Closeable {
    private val setup = Mutex()
    private var engine: QuickJs? = null
    private var unavailable = false
    @Volatile private var activeSessionKey: String? = null

    private data class CachedSurface(
        val source: String,
        val streaming: Boolean,
        val result: GenuiMountResult,
    )

    private val surfaces = BoundedLruCache<String, CachedSurface>(
        maxEntries = SURFACE_CACHE_LIMIT,
        maxWeight = SURFACE_CACHE_LIMIT,
    )
    private val renderableCache = BoundedLruCache<String, Boolean>(
        maxEntries = RENDERABLE_CACHE_LIMIT,
        maxWeight = RENDERABLE_CACHE_LIMIT,
    )

    /** Returns the latest mounted tree for [surfaceId] when its `(source, streaming)` still matches. */
    fun cached(surfaceId: String, source: String, streaming: Boolean): GenuiMountResult? =
        surfaces.get(surfaceId)?.takeIf { it.source == source && it.streaming == streaming }?.result

    /** Returns the last non-empty tree for [surfaceId] (used while streaming updates compile). */
    fun cachedAny(surfaceId: String): GenuiMountResult? = surfaces.get(surfaceId)?.result

    suspend fun mount(surfaceId: String, source: String, streaming: Boolean): GenuiMountResult? {
        if (source.toByteArray(Charsets.UTF_8).size > GenuiCatalog.MAX_SOURCE_BYTES) return null
        val js = engine() ?: return null
        val raw = try {
            js.evaluate<String>(
                "lodyGenui.mount(${JSONObject.quote(surfaceId)}, ${JSONObject.quote(source)}, $streaming)",
                "genui-mount.js",
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return null
        }
        val decoded = GenuiWireCodec.decodeMount(raw) ?: return null
        surfaces.put(surfaceId, CachedSurface(source, streaming, decoded))
        if (!streaming) {
            renderableCache.put(source, !decoded.fatal)
        }
        return decoded
    }

    suspend fun invoke(
        surfaceId: String,
        handler: GenuiValue.FunctionRef,
        args: List<Any?> = emptyList(),
    ): GenuiInvokeResult {
        val js = engine() ?: return GenuiInvokeResult(emptyList(), changed = false)
        val encodedArgs = GenuiWireCodec.encodeArgs(args)
        return try {
            val raw = js.evaluate<String>(
                "lodyGenui.invoke(${JSONObject.quote(surfaceId)}, ${handler.generation}, ${handler.index}, ${JSONObject.quote(encodedArgs)})",
                "genui-invoke.js",
            )
            GenuiWireCodec.decodeInvoke(raw)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            GenuiInvokeResult(emptyList(), changed = false)
        }
    }

    /**
     * Runs [handler] and re-renders [surfaceId] in one QuickJS round-trip whenever state or
     * diagnostics changed, updating the surface cache synchronously before returning.
     */
    suspend fun invokeAndMount(
        surfaceId: String,
        source: String,
        streaming: Boolean,
        handler: GenuiValue.FunctionRef,
        args: List<Any?> = emptyList(),
    ): GenuiInvokeAndMountResult {
        val js = engine() ?: return GenuiInvokeAndMountResult(emptyList(), changed = false, tree = null)
        val encodedArgs = GenuiWireCodec.encodeArgs(args)
        return try {
            val raw = js.evaluate<String>(
                "lodyGenui.invokeAndMount(${JSONObject.quote(surfaceId)}, ${handler.generation}, ${handler.index}, ${JSONObject.quote(encodedArgs)})",
                "genui-invoke.js",
            )
            val result = GenuiWireCodec.decodeInvokeAndMount(raw)
            result.tree?.let { tree ->
                surfaces.put(surfaceId, CachedSurface(source, streaming, tree))
            }
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            GenuiInvokeAndMountResult(emptyList(), changed = false, tree = null)
        }
    }

    /**
     * Evaluates one registered `useInterval` callback outside event context (`lody.*` stays
     * blocked) and re-renders [surfaceId] in the same round-trip when state or diagnostics change.
     */
    suspend fun tickInterval(
        surfaceId: String,
        source: String,
        streaming: Boolean,
        generation: Int,
        index: Int,
    ): GenuiTickResult {
        val js = engine() ?: return GenuiTickResult(changed = false, tree = null)
        return try {
            val raw = js.evaluate<String>(
                "lodyGenui.tickInterval(${JSONObject.quote(surfaceId)}, $generation, $index)",
                "genui-tick.js",
            )
            val result = GenuiWireCodec.decodeTick(raw)
            result.tree?.let { tree ->
                surfaces.put(surfaceId, CachedSurface(source, streaming, tree))
            }
            result
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            GenuiTickResult(changed = false, tree = null)
        }
    }

    suspend fun renderable(source: String): Boolean {
        if (source.isBlank() || source.toByteArray(Charsets.UTF_8).size > GenuiCatalog.MAX_SOURCE_BYTES) return false
        renderableCache.get(source)?.let { return it }
        val js = engine() ?: return false
        val ok = try {
            js.evaluate<Boolean>(
                "lodyGenui.renderable(${JSONObject.quote(source)})",
                "genui-renderable.js",
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        renderableCache.put(source, ok)
        return ok
    }

    suspend fun inlineTag(source: String): GenuiInlineTag? {
        val js = engine() ?: return null
        val raw = try {
            js.evaluate<String?>(
                "lodyGenui.inlineTag(${JSONObject.quote(source)})",
                "genui-inline.js",
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return null
        }
        return GenuiWireCodec.decodeInlineTag(raw)
    }

    /** Clears surface state only when switching to a different conversation. */
    suspend fun resetForSession(sessionKey: String) {
        val previous = activeSessionKey
        if (previous == sessionKey) return
        activeSessionKey = sessionKey
        if (previous != null) reset()
    }

    /** Clears all surface state and compiled programs when switching conversations. */
    suspend fun reset() {
        surfaces.clear()
        val js = setup.withLock { engine } ?: return
        try {
            js.evaluate<Any?>("lodyGenui.reset()", "genui-reset.js")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Unit
        }
    }

    private suspend fun engine(): QuickJs? = setup.withLock {
        engine?.let { return it }
        if (unavailable) return null
        var created: QuickJs? = null
        try {
            created = QuickJs.create(Dispatchers.Default)
            created.memoryLimit = MEMORY_LIMIT_BYTES
            created.evaluate<Any?>(loadScript(), ASSET)
            engine = created
            created
        } catch (cancelled: CancellationException) {
            created?.close()
            throw cancelled
        } catch (_: Throwable) {
            created?.close()
            unavailable = true
            null
        }
    }

    override fun close() {
        surfaces.clear()
        renderableCache.clear()
        engine?.close()
        engine = null
    }

    companion object {
        const val ASSET = "markdown/GenuiRender.js"
        private const val MEMORY_LIMIT_BYTES = 64L shl 20
        private const val SURFACE_CACHE_LIMIT = 64
        private const val RENDERABLE_CACHE_LIMIT = 128

        @Volatile private var shared: GenuiBridge? = null

        fun get(context: Context): GenuiBridge = shared ?: synchronized(this) {
            shared ?: context.applicationContext.let { app ->
                GenuiBridge { app.assets.open(ASSET).bufferedReader().use { it.readText() } }
            }.also { shared = it }
        }
    }
}
