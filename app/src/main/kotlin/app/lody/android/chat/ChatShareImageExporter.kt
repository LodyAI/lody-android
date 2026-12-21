package app.lody.android.chat

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PorterDuff
import android.net.Uri
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.core.content.FileProvider
import app.lody.android.R
import app.lody.android.chat.genui.GenuiBridge
import app.lody.android.chat.genui.GenuiMountResult
import app.lody.android.chat.genui.genuiFenceSource
import app.lody.android.designsystem.LodyDarkColors
import app.lody.android.designsystem.LodyLightColors
import app.lody.android.runtime.ShareCardMessage
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.math.ceil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal sealed interface ShareImageExportResult {
    data class Success(val file: File, val uri: Uri) : ShareImageExportResult
    data object TooLarge : ShareImageExportResult
    data object Aborted : ShareImageExportResult
    data object Failed : ShareImageExportResult
}

/**
 * Renders [ChatShareCard] offscreen in bounded horizontal strips (`<= 2048 px` tall) and streams
 * straight RGBA scanlines into a PNG inside `cacheDir/shared-images/chat-share/<uuid>/`.
 */
internal object ChatShareImageExporter {
    private const val CACHE_DIR = "shared-images/chat-share"
    private const val STALE_MAX_AGE_MS = 15L * 60L * 1_000L

    fun clearCache(context: Context) {
        runCatching {
            File(context.cacheDir, CACHE_DIR).deleteRecursively()
        }
    }

    fun pruneStaleCache(context: Context, nowMs: Long = System.currentTimeMillis()) {
        runCatching {
            val root = File(context.cacheDir, CACHE_DIR)
            if (!root.isDirectory) return
            root.listFiles()?.forEach { child ->
                if (nowMs - child.lastModified() > STALE_MAX_AGE_MS) {
                    child.deleteRecursively()
                }
            }
        }
    }

    fun deleteStagedFile(file: File?) {
        if (file == null) return
        runCatching {
            val parent = file.parentFile
            file.delete()
            if (parent != null && parent.name.length == 36) {
                parent.deleteRecursively()
            }
        }
    }

    suspend fun renderToPng(
        context: Context,
        messages: List<ShareCardMessage>,
        title: String,
        destination: ShareCardDestination,
        mat: Int,
        theme: ShareCardTheme,
        backdrop: ShareCardBackdrop,
        meta: ShareCardMeta,
        canProceed: () -> Boolean,
    ): ShareImageExportResult = withContext(Dispatchers.Main) {
        if (!canProceed() || messages.isEmpty()) return@withContext ShareImageExportResult.Aborted
        val activity = context.findActivity() ?: return@withContext ShareImageExportResult.Failed
        val rootView = activity.findViewById<ViewGroup>(android.R.id.content)
            ?: return@withContext ShareImageExportResult.Failed

        withContext(Dispatchers.IO) { pruneStaleCache(context) }

        val diagramCache = prewarmMermaidDiagrams(context, messages, theme)
        val genuiCache = prewarmGenuiSurfaces(context, messages)
        if (!canProceed()) return@withContext ShareImageExportResult.Aborted

        val outerWidthDp = ShareCardModel.outerWidthDp(destination, backdrop, mat)
        var renderScale by mutableFloatStateOf(ShareCardModel.TARGET_EXPORT_SCALE)
        val initialWidthPx = ceil(outerWidthDp * ShareCardModel.TARGET_EXPORT_SCALE).toInt().coerceAtLeast(1)

        // Custom ViewGroup keeps its own footprint 1x1 in the activity root while always
        // measuring and laying out ComposeView at the full export width and natural height,
        // preventing Window/ViewRootImpl traversals from crushing ComposeView to 1x1 between
        // layout and strip drawing.
        val host = OffscreenShareHost(activity, initialWidthPx)
        val composeView = ComposeView(activity).apply {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(density = renderScale, fontScale = 1f)) {
                    ChatShareCard(
                        messages = messages,
                        title = title,
                        destination = destination,
                        mat = mat,
                        theme = theme,
                        backdrop = backdrop,
                        meta = meta,
                        diagramCache = diagramCache,
                        genuiCache = genuiCache,
                    )
                }
            }
        }
        host.addView(
            composeView,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        var outputFile: File? = null
        try {
            rootView.addView(host, ViewGroup.LayoutParams(1, 1))
            // Allow WindowRecomposer to attach and complete initial composition at export width.
            withFrameNanos { }
            withFrameNanos { }

            var targetWidthPx = initialWidthPx
            var (_, measuredHeightPx) = host.measureAndLayoutChild(targetWidthPx)
            var plan = when (
                val resolved = ShareCardModel.exportPlan(
                    outerWidthDp = outerWidthDp.toFloat(),
                    outerHeightDp = measuredHeightPx / renderScale,
                )
            ) {
                is ShareExportPlan.Ready -> resolved
                ShareExportPlan.TooLarge -> return@withContext ShareImageExportResult.TooLarge
            }

            // Re-measure if tall selections stepped down from TARGET_EXPORT_SCALE (up to 2 passes
            // in case line wrapping at the reduced scale nudges height past MAX_EXPORT_HEIGHT_PX).
            repeat(2) {
                if (plan.scale != renderScale) {
                    renderScale = plan.scale
                    targetWidthPx = plan.pixelWidth
                    host.targetWidthPx = targetWidthPx
                    host.requestLayout()
                    withFrameNanos { }
                    withFrameNanos { }
                    val (_, nextHeightPx) = host.measureAndLayoutChild(targetWidthPx)
                    measuredHeightPx = nextHeightPx
                    plan = when (
                        val adjusted = ShareCardModel.exportPlan(
                            outerWidthDp = outerWidthDp.toFloat(),
                            outerHeightDp = measuredHeightPx / renderScale,
                            targetScale = renderScale,
                        )
                    ) {
                        is ShareExportPlan.Ready -> adjusted
                        ShareExportPlan.TooLarge -> return@withContext ShareImageExportResult.TooLarge
                    }
                }
            }
            if (plan.scale != renderScale) return@withContext ShareImageExportResult.TooLarge

            val finalWidthPx = plan.pixelWidth
            val finalHeightPx = measuredHeightPx.coerceAtLeast(1)
            if (finalHeightPx > ShareCardModel.MAX_EXPORT_HEIGHT_PX) {
                return@withContext ShareImageExportResult.TooLarge
            }
            val finalStrips = ArrayList<IntRange>()
            var stripY = 0
            while (stripY < finalHeightPx) {
                val stripEnd = minOf(finalHeightPx, stripY + ShareCardModel.STRIP_HEIGHT_PX)
                finalStrips += stripY until stripEnd
                stripY = stripEnd
            }

            host.ensureChildBounds(finalWidthPx, finalHeightPx)
            withFrameNanos { }

            if (!canProceed()) return@withContext ShareImageExportResult.Aborted

            val stageDir = File(File(context.cacheDir, CACHE_DIR), UUID.randomUUID().toString())
            withContext(Dispatchers.IO) { stageDir.mkdirs() }
            val file = File(stageDir, ShareCardModel.sanitizeFileName(title))
            outputFile = file

            val maxStripHeight = finalStrips.maxOf { it.last - it.first + 1 }.coerceAtLeast(1)
            val stripBitmap = Bitmap.createBitmap(finalWidthPx, maxStripHeight, Bitmap.Config.ARGB_8888)
            val stripCanvas = Canvas(stripBitmap)
            val rowArgb = IntArray(finalWidthPx)

            try {
                BufferedOutputStream(FileOutputStream(file)).use { out ->
                    StreamingPngWriter(out, finalWidthPx, finalHeightPx).use { png ->
                        for (strip in finalStrips) {
                            coroutineContext.ensureActive()
                            if (!canProceed()) {
                                deleteStagedFile(file)
                                return@withContext ShareImageExportResult.Aborted
                            }
                            host.ensureChildBounds(finalWidthPx, finalHeightPx)
                            val stripHeight = strip.last - strip.first + 1
                            stripCanvas.drawColor(0, PorterDuff.Mode.CLEAR)
                            stripCanvas.save()
                            stripCanvas.clipRect(0, 0, finalWidthPx, stripHeight)
                            stripCanvas.translate(0f, -strip.first.toFloat())
                            composeView.draw(stripCanvas)
                            stripCanvas.restore()

                            withContext(Dispatchers.Default) {
                                for (row in 0 until stripHeight) {
                                    stripBitmap.getPixels(rowArgb, 0, finalWidthPx, 0, row, finalWidthPx, 1)
                                    png.writeArgbRow(rowArgb)
                                }
                            }
                        }
                    }
                }
            } finally {
                stripBitmap.recycle()
            }

            if (!canProceed()) {
                deleteStagedFile(file)
                return@withContext ShareImageExportResult.Aborted
            }

            val uri = FileProvider.getUriForFile(context, "${context.packageName}.images", file)
            ShareImageExportResult.Success(file = file, uri = uri)
        } catch (cancelled: CancellationException) {
            deleteStagedFile(outputFile)
            throw cancelled
        } catch (_: Throwable) {
            deleteStagedFile(outputFile)
            ShareImageExportResult.Failed
        } finally {
            runCatching { rootView.removeView(host) }
        }
    }

    fun copyUriToClipboard(context: Context, uri: Uri, label: String) {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newUri(context.contentResolver, label, uri))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            Toast.makeText(context, R.string.share_image_copied, Toast.LENGTH_SHORT).show()
        }
    }

    private suspend fun prewarmMermaidDiagrams(
        context: Context,
        messages: List<ShareCardMessage>,
        theme: ShareCardTheme,
    ): Map<String, MermaidDiagram> {
        val colors = if (theme == ShareCardTheme.Dark) LodyDarkColors else LodyLightColors
        val palette = shareMermaidPalette(colors)
        val diagrams = MermaidDiagrams.get(context)
        val rendered = LinkedHashMap<String, MermaidDiagram>()
        for (message in messages) {
            val markdownTexts = if (message.role == "assistant") {
                listOf(message.text)
            } else {
                message.references
                    .filter { it.kind == "quote" || it.kind == "message_quote" }
                    .mapNotNull { ref ->
                        if (ref.kind == "quote" && ref.label.isNotBlank()) return@mapNotNull ref.label
                        if (ref.start >= 0 && ref.end <= message.text.length && ref.end > ref.start) {
                            val slice = message.text.substring(ref.start, ref.end)
                            (MessageQuotes.snapshotFromBlock(slice) ?: slice).takeIf { it.isNotBlank() }
                        } else {
                            ref.label.takeIf { it.isNotBlank() }
                        }
                    }
            }
            for (markdown in markdownTexts) {
                for (block in MarkdownBlockSplitter.split(markdown)) {
                    val source = mermaidSource(block) ?: continue
                    val key = palette.key + source
                    if (key in rendered) continue
                    val diagram = diagrams.cached(source, palette) ?: diagrams.render(source, palette)
                    if (diagram != null) rendered[key] = diagram
                }
            }
        }
        return rendered
    }

    private suspend fun prewarmGenuiSurfaces(
        context: Context,
        messages: List<ShareCardMessage>,
    ): Map<String, GenuiMountResult> {
        val bridge = GenuiBridge.get(context)
        val rendered = LinkedHashMap<String, GenuiMountResult>()
        for (message in messages) {
            val markdownTexts = if (message.role == "assistant") {
                listOf(message.text)
            } else {
                message.references
                    .filter { it.kind == "quote" || it.kind == "message_quote" }
                    .mapNotNull { ref ->
                        if (ref.kind == "quote" && ref.label.isNotBlank()) return@mapNotNull ref.label
                        if (ref.start >= 0 && ref.end <= message.text.length && ref.end > ref.start) {
                            val slice = message.text.substring(ref.start, ref.end)
                            (MessageQuotes.snapshotFromBlock(slice) ?: slice).takeIf { it.isNotBlank() }
                        } else {
                            ref.label.takeIf { it.isNotBlank() }
                        }
                    }
            }
            for (markdown in markdownTexts) {
                for (block in MarkdownBlockSplitter.split(markdown)) {
                    val fence = genuiFenceSource(block, allowUnclosed = false) ?: continue
                    if (fence.source in rendered) continue
                    val surfaceId = "share:${fence.source}"
                    val mounted = bridge.cached(surfaceId, fence.source, false)
                        ?: bridge.mount(surfaceId, fence.source, streaming = false)
                    if (mounted != null && !mounted.fatal && mounted.nodes.isNotEmpty()) {
                        rendered[fence.source] = mounted
                    }
                }
            }
        }
        return rendered
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}

/**
 * Offscreen host for [ComposeView] export rendering. Keeps its own footprint `1x1` in the activity
 * root (invisible and translated offscreen) while always measuring its child at the exact export
 * width and unconstrained natural height, so `ViewRootImpl` traversals never shrink the child back
 * to `1x1` before or between strip draws.
 */
internal class OffscreenShareHost(
    context: Context,
    var targetWidthPx: Int,
) : ViewGroup(context) {
    init {
        clipChildren = false
        clipToPadding = false
        alpha = 0f
        translationX = -100_000f
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    fun measureAndLayoutChild(widthPx: Int): Pair<Int, Int> {
        targetWidthPx = widthPx.coerceAtLeast(1)
        val child = getChildAt(0) ?: return 0 to 0
        child.measure(
            MeasureSpec.makeMeasureSpec(targetWidthPx, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        val w = child.measuredWidth.coerceAtLeast(1)
        val h = child.measuredHeight.coerceAtLeast(1)
        child.layout(0, 0, w, h)
        return w to h
    }

    fun ensureChildBounds(widthPx: Int, heightPx: Int) {
        targetWidthPx = widthPx.coerceAtLeast(1)
        val safeHeight = heightPx.coerceAtLeast(1)
        val child = getChildAt(0) ?: return
        if (child.width != targetWidthPx || child.height != safeHeight || child.isLayoutRequested) {
            child.measure(
                MeasureSpec.makeMeasureSpec(targetWidthPx, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(safeHeight, MeasureSpec.EXACTLY),
            )
            child.layout(0, 0, targetWidthPx, safeHeight)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val childWidthSpec = MeasureSpec.makeMeasureSpec(targetWidthPx.coerceAtLeast(1), MeasureSpec.EXACTLY)
        val childHeightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for (i in 0 until childCount) {
            getChildAt(i).measure(childWidthSpec, childHeightSpec)
        }
        setMeasuredDimension(1, 1)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            child.layout(0, 0, child.measuredWidth.coerceAtLeast(1), child.measuredHeight.coerceAtLeast(1))
        }
    }
}

/**
 * Minimal streaming RGBA PNG encoder (`colorType = 6`, `bitDepth = 8`) backed by `java.util.zip.Deflater`.
 * Encodes scanline-by-scanline so multi-strip 16,384 px exports never allocate a full-height Bitmap.
 */
internal class StreamingPngWriter(
    private val out: OutputStream,
    private val width: Int,
    private val height: Int,
) : AutoCloseable {
    private val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
    private val scanline = ByteArray(1 + width * 4)
    private val deflateBuf = ByteArray(64 * 1024)
    private var rowsWritten = 0
    private var closed = false

    init {
        require(width > 0 && height > 0)
        out.write(PNG_SIGNATURE)
        val ihdr = ByteBuffer.allocate(13)
            .putInt(width)
            .putInt(height)
            .put(8.toByte()) // bit depth
            .put(6.toByte()) // RGBA
            .put(0.toByte()) // deflate
            .put(0.toByte()) // adaptive filter
            .put(0.toByte()) // non-interlaced
            .array()
        writeChunk("IHDR", ihdr, 0, ihdr.size)
    }

    fun writeArgbRow(argbRow: IntArray) {
        check(!closed && rowsWritten < height && argbRow.size >= width)
        // Filter type 1 (Sub) compresses flat card fills and text runs markedly smaller than 0.
        scanline[0] = 1
        var prevR = 0
        var prevG = 0
        var prevB = 0
        var prevA = 0
        var offset = 1
        for (x in 0 until width) {
            val px = argbRow[x]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val a = (px ushr 24) and 0xFF
            scanline[offset] = (r - prevR).toByte()
            scanline[offset + 1] = (g - prevG).toByte()
            scanline[offset + 2] = (b - prevB).toByte()
            scanline[offset + 3] = (a - prevA).toByte()
            prevR = r
            prevG = g
            prevB = b
            prevA = a
            offset += 4
        }
        deflater.setInput(scanline)
        drainDeflater(finish = false)
        rowsWritten++
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            if (rowsWritten == height) {
                deflater.finish()
                drainDeflater(finish = true)
                writeChunk("IEND", ByteArray(0), 0, 0)
                out.flush()
            }
        } finally {
            deflater.end()
        }
    }

    private fun drainDeflater(finish: Boolean) {
        while (if (finish) !deflater.finished() else !deflater.needsInput()) {
            val count = deflater.deflate(deflateBuf)
            if (count > 0) {
                writeChunk("IDAT", deflateBuf, 0, count)
            } else if (!finish) {
                break
            }
        }
    }

    private fun writeChunk(type: String, data: ByteArray, offset: Int, length: Int) {
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        val lenBytes = ByteBuffer.allocate(4).putInt(length).array()
        out.write(lenBytes)
        out.write(typeBytes)
        if (length > 0) out.write(data, offset, length)
        val crc = CRC32()
        crc.update(typeBytes)
        if (length > 0) crc.update(data, offset, length)
        val crcBytes = ByteBuffer.allocate(4).putInt(crc.value.toInt()).array()
        out.write(crcBytes)
    }

    companion object {
        private val PNG_SIGNATURE = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
        )
    }
}
