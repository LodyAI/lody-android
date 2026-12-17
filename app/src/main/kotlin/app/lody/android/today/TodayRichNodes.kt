package app.lody.android.today

import kotlin.math.max

/**
 * Today rich nodes (Lody `.agents/docs/today-rich-nodes.md`): code blocks, GFM tables and
 * images rendered from the rows the Rust runtime publishes. Android renders them and keeps
 * text editing; inserting images and editing table structure stay desktop/Web only.
 */
enum class TodayNodeKind { Text, Code, Table }

enum class TodayImageTransport { Cloud, Local }

/** One image below a row's text (§1 `image`); the encryption manifest never reaches Kotlin. */
data class TodayImageRef(
    val assetId: String,
    val transport: TodayImageTransport,
    val machineId: String?,
    val mime: String,
    val bytes: Long,
    val width: Long,
    val height: Long,
    val displayWidth: Double?,
    val displayHeight: Double?,
    val alt: String?,
    val encrypted: Boolean,
    /** Standard-base64 ThumbHash for the blurred placeholder, when the writer stored one. */
    val thumbhash: String? = null,
) {
    /**
     * Images this phone can never download: local-only images live in another computer's daemon
     * store. Encrypted cloud images resolve (`today_resolve_image` decrypts them).
     */
    val unavailableReason: TodayImageUnavailable?
        get() = if (transport == TodayImageTransport.Local) TodayImageUnavailable.OtherMachine else null
}

enum class TodayImageUnavailable { OtherMachine }

/** The §4 box, in the same unit as the `available` width it was computed for. */
data class TodayImageBox(val width: Int, val height: Int, val fullHeight: Int, val cropped: Boolean)

/** "Copy link" clipboard payload (§2). */
data class TodayNodeLink(
    val lodyUrl: String,
    val webUrl: String?,
    val plainText: String,
    val markdown: String,
    val html: String,
    val label: String,
)

/** Native helpers behind the rich renderers; production calls the UniFFI free functions. */
/** A decoded ThumbHash preview (at most 32 px per side), as ARGB pixels row by row. */
class TodayThumbHash(val width: Int, val height: Int, val argb: IntArray)

interface TodayRichNative {
    /** Decodes [hash]; `null` when it is malformed or the native library is unavailable. */
    fun thumbhash(hash: String): TodayThumbHash? = null

    fun imageBox(image: TodayImageRef, available: Double, expanded: Boolean): TodayImageBox?
    fun nodeLink(
        workspaceId: String,
        userId: String,
        date: String,
        nodeId: String,
        labelText: String,
        webOrigin: String?,
        workspaceSlug: String?,
    ): TodayNodeLink?
}

/** Code block folding (§4: more than 20 lines fold to 20 with "Show all"). */
object TodayCodeBlock {
    const val FOLDED_LINES = 20

    fun lines(text: String): List<String> = text.split('\n')

    fun isFoldable(text: String): Boolean = lines(text).size > FOLDED_LINES

    fun visibleText(text: String, expanded: Boolean): String =
        if (expanded || !isFoldable(text)) text else lines(text).take(FOLDED_LINES).joinToString("\n")

    /** The fence language shown above the code; `null` hides the label. */
    fun languageLabel(lang: String?): String? = lang?.trim()?.takeIf { it.isNotEmpty() }
}

enum class TodayTableAlign { Start, Center, End }

/** A read-only GFM table: header row, per-column alignment and body rows padded to one width. */
data class TodayGfmTable(
    val header: List<String>,
    val alignments: List<TodayTableAlign>,
    val rows: List<List<String>>,
) {
    val columnCount: Int get() = header.size

    companion object {
        /**
         * Parses the node's GFM `text` (§1 `table`): `|`-delimited lines, a delimiter row as the
         * second line, `\|` inside cells and `<br>` for in-cell breaks. Ragged rows are padded or
         * truncated to the header width. Returns `null` when the text is not a table, so the row
         * falls back to plain text.
         */
        fun parse(text: String): TodayGfmTable? {
            val lines = text.split('\n').map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.size < 2) return null
            val header = splitRow(lines[0]) ?: return null
            val delimiter = splitRow(lines[1]) ?: return null
            if (header.isEmpty() || delimiter.size != header.size) return null
            val alignments = delimiter.map { cell -> alignment(cell) ?: return null }
            val width = header.size
            val rows = lines.drop(2).map { line ->
                val cells = splitRow(line) ?: listOf(line)
                List(width) { index -> cells.getOrElse(index) { "" } }
            }
            return TodayGfmTable(header, alignments, rows)
        }

        private val DELIMITER = Regex("^:?-+:?$")
        private val BREAK = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)

        private fun alignment(cell: String): TodayTableAlign? {
            val trimmed = cell.trim()
            if (!DELIMITER.matches(trimmed)) return null
            val left = trimmed.startsWith(':')
            val right = trimmed.endsWith(':')
            return when {
                left && right -> TodayTableAlign.Center
                right -> TodayTableAlign.End
                else -> TodayTableAlign.Start
            }
        }

        private fun splitRow(line: String): List<String>? {
            if ('|' !in line) return null
            var body = line
            if (body.startsWith('|')) body = body.substring(1)
            if (body.endsWith('|') && !body.endsWith("\\|")) body = body.dropLast(1)
            val cells = ArrayList<String>()
            val current = StringBuilder()
            var index = 0
            while (index < body.length) {
                val ch = body[index]
                if (ch == '\\' && index + 1 < body.length && body[index + 1] == '|') {
                    current.append('|')
                    index += 2
                    continue
                }
                if (ch == '|') {
                    cells.add(cell(current))
                    current.clear()
                } else {
                    current.append(ch)
                }
                index += 1
            }
            cells.add(cell(current))
            return cells
        }

        private fun cell(raw: CharSequence): String = raw.toString().trim().replace(BREAK, "\n")
    }
}

/** The table a row renders: its structured grid, else its GFM `text` parsed (rows from older writers). */
fun todayTableOf(row: TodayNodeRow): TodayGfmTable? =
    if (row.kind == TodayNodeKind.Table) row.table ?: TodayGfmTable.parse(row.text) else null

/** UniFFI RGBA bytes (row-major, 4 per pixel) as Android ARGB ints. */
fun todayRgbaToArgb(rgba: ByteArray): IntArray = IntArray(rgba.size / 4) { index ->
    val at = index * 4
    fun channel(offset: Int) = rgba[at + offset].toInt() and 0xFF
    (channel(3) shl 24) or (channel(0) shl 16) or (channel(1) shl 8) or channel(2)
}

/**
 * Decode sampling for Today images: the largest power-of-two `inSampleSize` that still keeps the
 * decoded width at or above [targetWidth], then halves further until the bitmap holds at most
 * [maxPixels]. Very tall screenshots (10k+ px) would otherwise exceed the canvas bitmap limit and
 * draw blank, or run the process out of memory.
 */
fun todayImageSampleSize(sourceWidth: Int, sourceHeight: Int, targetWidth: Int, maxPixels: Long): Int {
    if (sourceWidth <= 0 || sourceHeight <= 0) return 1
    var sample = 1
    val target = max(1, targetWidth)
    while (sourceWidth / (sample * 2) >= target) sample *= 2
    while ((sourceWidth.toLong() / sample) * (sourceHeight.toLong() / sample) > maxPixels) sample *= 2
    return sample
}

/** The node's plain text for "Copy link" labels: mentions become their displayed titles. */
fun todayPlainLabel(
    text: String,
    mentions: List<TodayMentionRef>,
    mentionTitle: (TodayMentionRef) -> String,
): String {
    if (mentions.isEmpty()) return text
    val byStart = mentions.associateBy { it.start }
    val out = StringBuilder(text.length)
    text.forEachIndexed { index, ch ->
        if (ch == TodayRichTextCodec.MENTION_CHAR) {
            byStart[index]?.let { out.append(mentionTitle(it)) }
        } else {
            out.append(ch)
        }
    }
    return out.toString()
}
