package app.lody.android.today

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lody.android.R
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** What a Today row needs from its screen to render rich nodes. */
class TodayRichHost(
    val native: TodayRichNative,
    /** The node's image file, or `null` when it cannot be loaded now. */
    val resolveImage: suspend (date: String, nodeId: String) -> String?,
    val onOpenImage: (path: String, image: TodayImageRef) -> Unit,
    val onCopyCode: (code: String) -> Unit,
)

val LocalTodayRichHost = staticCompositionLocalOf<TodayRichHost?> { null }

private val CodeShape = RoundedCornerShape(8.dp)
private const val TABLE_CELL_MAX_WIDTH_DP = 320
private const val IMAGE_MAX_DECODED_PIXELS = 12_000_000L
private const val IMAGE_TILE_ROWS = 2048

/**
 * A code node in browse mode (§4): language label, copy button, monospace text that scrolls
 * horizontally without wrapping, folded to 20 lines with "Show all". Tapping the code edits it.
 */
@Composable
fun TodayCodeBlockView(
    text: String,
    lang: String?,
    colors: TodayColors,
    modifier: Modifier = Modifier,
    onTapCode: (modelOffset: Int) -> Unit,
    onLongPress: (() -> Unit)?,
) {
    val host = LocalTodayRichHost.current
    var expanded by remember { mutableStateOf(false) }
    val lineCount = remember(text) { TodayCodeBlock.lines(text).size }
    val shown = remember(text, expanded) { TodayCodeBlock.visibleText(text, expanded) }
    val codeStyle = LodyTheme.typography.code.copy(color = colors.label)
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Column(
        modifier
            .fillMaxWidth()
            .clip(CodeShape)
            .background(colors.cardFill)
            .border(0.5.dp, colors.separator, CodeShape),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 10.dp, end = 2.dp, top = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                TodayCodeBlock.languageLabel(lang) ?: stringResource(R.string.today_code_label),
                style = LodyTheme.typography.codeSmall,
                fontSize = 11.sp,
                color = colors.secondaryLabel,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            if (host != null) {
                val copyLabel = stringResource(R.string.today_code_copy)
                Box(
                    Modifier
                        .size(36.dp)
                        .clickable(role = Role.Button) { host.onCopyCode(text) }
                        .semantics { contentDescription = copyLabel },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(LodyIcons.Copy, contentDescription = null, tint = colors.secondaryLabel, modifier = Modifier.size(16.dp))
                }
            }
        }
        Box(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            Text(
                shown,
                style = codeStyle,
                softWrap = false,
                onTextLayout = { layout = it },
                modifier = Modifier
                    .padding(start = 10.dp, end = 10.dp, bottom = 10.dp)
                    .heightIn(min = 20.dp)
                    .pointerInput(shown, onLongPress) {
                        detectTapGestures(
                            onTap = { pos -> onTapCode(layout?.getOffsetForPosition(pos)?.coerceIn(0, shown.length) ?: text.length) },
                            onLongPress = onLongPress?.let { handler -> { handler() } },
                        )
                    },
            )
        }
        if (lineCount > TodayCodeBlock.FOLDED_LINES) {
            Text(
                if (expanded) stringResource(R.string.today_code_show_less) else stringResource(R.string.today_code_show_all, lineCount),
                style = LodyTheme.typography.footnote,
                color = colors.accent,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button) { expanded = !expanded }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
    }
}

/**
 * A table node (§4), read-only: header emphasized, cells wrap up to 320 dp, and the grid scrolls
 * horizontally inside the row instead of widening the page.
 */
@Composable
fun TodayTableView(
    table: TodayGfmTable,
    colors: TodayColors,
    modifier: Modifier = Modifier,
    onLongPress: (() -> Unit)?,
) {
    val density = LocalDensity.current
    val maxCellPx = with(density) { TABLE_CELL_MAX_WIDTH_DP.dp.roundToPx() }
    val strokePx = with(density) { 0.5.dp.toPx() }
    val bodyStyle = LodyTheme.typography.body.copy(fontSize = 14.sp, lineHeight = 20.sp, color = colors.label)
    val headerStyle = bodyStyle.copy(fontWeight = FontWeight.SemiBold)
    val columns = table.columnCount
    val rows = listOf(table.header) + table.rows
    Box(
        modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .pointerInput(onLongPress) { detectTapGestures(onLongPress = onLongPress?.let { handler -> { handler() } }) },
    ) {
        Layout(
            content = {
                rows.forEachIndexed { rowIndex, cells ->
                    cells.forEachIndexed { col, cell ->
                        Text(
                            cell,
                            style = if (rowIndex == 0) headerStyle else bodyStyle,
                            textAlign = when (table.alignments.getOrNull(col)) {
                                TodayTableAlign.Center -> TextAlign.Center
                                TodayTableAlign.End -> TextAlign.End
                                else -> TextAlign.Start
                            },
                            modifier = Modifier
                                .background(if (rowIndex == 0) colors.cardFill else Color.Transparent)
                                .drawBehind {
                                    // Right and bottom rules; the outer border closes the grid.
                                    drawLine(colors.separator, Offset(size.width, 0f), Offset(size.width, size.height), strokePx)
                                    drawLine(colors.separator, Offset(0f, size.height), Offset(size.width, size.height), strokePx)
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                    }
                }
            },
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .border(0.5.dp, colors.separator, RoundedCornerShape(6.dp)),
        ) { measurables, _ ->
            val widths = IntArray(columns)
            measurables.forEachIndexed { index, measurable ->
                val col = index % columns
                widths[col] = max(widths[col], min(maxCellPx, measurable.maxIntrinsicWidth(Constraints.Infinity)))
            }
            // Every cell of a row takes the row's height so the rules line up.
            val heights = IntArray(rows.size) { row ->
                (0 until columns).maxOf { col -> measurables[row * columns + col].minIntrinsicHeight(widths[col]) }
            }
            val placeables = measurables.mapIndexed { index, measurable ->
                measurable.measure(Constraints.fixed(widths[index % columns], heights[index / columns]))
            }
            val totalWidth = widths.sum()
            val totalHeight = heights.sum()
            layout(totalWidth, totalHeight) {
                var y = 0
                for (row in rows.indices) {
                    var x = 0
                    for (col in 0 until columns) {
                        placeables[row * columns + col].place(x, y)
                        x += widths[col]
                    }
                    y += heights[row]
                }
            }
        }
    }
}

/**
 * The image below a row's text (§4): sized by `today_image_display_box_for`, reserved before the
 * file loads, capped at 480 dp with a bottom fade and "Expand", and opened in the zoom viewer on tap.
 */
@Composable
fun TodayRowImageView(
    date: String,
    nodeId: String,
    image: TodayImageRef,
    colors: TodayColors,
    modifier: Modifier = Modifier,
    onLongPress: (() -> Unit)?,
) {
    val host = LocalTodayRichHost.current ?: return
    val unavailable = image.unavailableReason
    if (unavailable != null) {
        TodayImagePlaceholder(
            text = stringResource(R.string.today_image_other_machine),
            icon = LodyIcons.HardDrive,
            colors = colors,
            modifier = modifier,
        )
        return
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val available = maxWidth.value.toDouble()
        var expanded by remember(nodeId, image.assetId) { mutableStateOf(false) }
        val box = remember(image, available, expanded) { host.native.imageBox(image, available, expanded) } ?: return@BoxWithConstraints
        var attempt by remember(image.assetId) { mutableIntStateOf(0) }
        var path by remember(image.assetId) { mutableStateOf<String?>(null) }
        var failed by remember(image.assetId) { mutableStateOf(false) }
        LaunchedEffect(date, nodeId, image.assetId, attempt) {
            failed = false
            val resolved = host.resolveImage(date, nodeId)
            path = resolved
            failed = resolved == null
        }
        val density = LocalDensity.current
        val targetWidthPx = with(density) { box.width.dp.roundToPx() }
        val cropFraction = if (box.cropped && box.fullHeight > 0) box.height.toFloat() / box.fullHeight else 1f
        var tiles by remember(path) { mutableStateOf<List<ImageBitmap>?>(null) }
        LaunchedEffect(path, targetWidthPx, cropFraction) {
            val file = path ?: return@LaunchedEffect
            val decoded = withContext(Dispatchers.IO) { decodeTodayImageTiles(file, image.mime, targetWidthPx, cropFraction) }
            if (decoded == null) failed = true else tiles = decoded
        }
        val altText = image.alt?.ifBlank { null } ?: stringResource(R.string.today_image_default_alt)
        Column {
            Box(
                Modifier
                    .size(box.width.dp, box.height.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .semantics { contentDescription = altText }
                    .pointerInput(path, failed, onLongPress) {
                        detectTapGestures(
                            onTap = {
                                val file = path
                                if (failed) attempt += 1 else if (file != null) host.onOpenImage(file, image)
                            },
                            onLongPress = onLongPress?.let { handler -> { handler() } },
                        )
                    },
            ) {
                val preview = remember(image.thumbhash) { image.thumbhash?.let(host.native::thumbhash) }
                TodayImageLoadingPlaceholder(preview = preview, colors = colors, modifier = Modifier.size(box.width.dp, box.height.dp))
                val shownTiles = tiles
                if (shownTiles != null && !failed) {
                    Column(Modifier.size(box.width.dp, box.height.dp)) {
                        shownTiles.forEach { tile ->
                            Image(
                                bitmap = tile,
                                contentDescription = null,
                                contentScale = ContentScale.FillBounds,
                                modifier = Modifier.fillMaxWidth().weight(tile.height.toFloat()),
                            )
                        }
                    }
                    if (box.cropped) {
                        Box(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(min(96, box.height / 3).dp)
                                .background(Brush.verticalGradient(listOf(Color.Transparent, colors.background))),
                        )
                    }
                } else if (failed) {
                    Text(
                        stringResource(R.string.today_image_failed),
                        style = LodyTheme.typography.footnote,
                        color = colors.secondaryLabel,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.align(Alignment.Center).padding(12.dp),
                    )
                }
            }
            if (box.cropped || expanded) {
                Text(
                    stringResource(if (expanded) R.string.today_image_collapse else R.string.today_image_expand),
                    style = LodyTheme.typography.footnote,
                    color = colors.accent,
                    modifier = Modifier
                        .clickable(role = Role.Button) { expanded = !expanded }
                        .padding(vertical = 6.dp, horizontal = 2.dp),
                )
            }
        }
    }
}

/**
 * Fills an image's reserved box until its pixels arrive (and behind a failure message): the
 * ThumbHash preview scaled up (it is already blurred at ≤ 32 px), or the flat card fill when the
 * image has none or it does not decode.
 */
@Composable
private fun TodayImageLoadingPlaceholder(preview: TodayThumbHash?, colors: TodayColors, modifier: Modifier = Modifier) {
    val bitmap = remember(preview) {
        preview?.let { Bitmap.createBitmap(it.argb, it.width, it.height, Bitmap.Config.ARGB_8888).asImageBitmap() }
    }
    Box(modifier.background(colors.cardFill)) {
        if (bitmap != null) {
            Image(bitmap = bitmap, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.matchParentSize())
        }
    }
}

@Composable
private fun TodayImagePlaceholder(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    colors: TodayColors,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(colors.cardFill)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, contentDescription = null, tint = colors.secondaryLabel, modifier = Modifier.size(16.dp))
        Text(text, style = LodyTheme.typography.footnote, color = colors.secondaryLabel)
    }
}

/**
 * Decodes the top [cropFraction] of the image at [path] into horizontal strips at most
 * [IMAGE_TILE_ROWS] decoded rows tall, sampled to about [targetWidthPx] wide and at most
 * [IMAGE_MAX_DECODED_PIXELS] in total. Strips keep every bitmap within the GPU texture limit, so a
 * 10k+ px screenshot neither draws blank nor exhausts memory. GIFs (no region decoding) decode
 * their first frame whole. Returns `null` when the file cannot be decoded.
 */
internal fun decodeTodayImageTiles(path: String, mime: String, targetWidthPx: Int, cropFraction: Float): List<ImageBitmap>? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    val width = bounds.outWidth
    val height = bounds.outHeight
    if (width <= 0 || height <= 0) return null
    val sourceHeight = max(1, min(height, ceil(height * cropFraction.coerceIn(0f, 1f)).toInt()))
    val sample = todayImageSampleSize(width, sourceHeight, targetWidthPx, IMAGE_MAX_DECODED_PIXELS)
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    return runCatching {
        if (mime.equals("image/gif", ignoreCase = true)) {
            val full = BitmapFactory.decodeFile(path, options) ?: return null
            val rows = min(full.height, max(1, sourceHeight / sample))
            val cropped = if (rows < full.height) Bitmap.createBitmap(full, 0, 0, full.width, rows) else full
            return listOf(cropped.asImageBitmap())
        }
        val decoder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            BitmapRegionDecoder.newInstance(path)
        } else {
            @Suppress("DEPRECATION")
            BitmapRegionDecoder.newInstance(path, false)
        } ?: return null
        try {
            val step = IMAGE_TILE_ROWS * sample
            val tiles = ArrayList<ImageBitmap>()
            var top = 0
            while (top < sourceHeight) {
                val bottom = min(sourceHeight, top + step)
                val bitmap = decoder.decodeRegion(Rect(0, top, width, bottom), options) ?: return null
                tiles.add(bitmap.asImageBitmap())
                top = bottom
            }
            tiles
        } finally {
            decoder.recycle()
        }
    }.getOrNull()
}
