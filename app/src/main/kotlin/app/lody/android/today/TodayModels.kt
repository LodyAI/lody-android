package app.lody.android.today

import app.lody.android.home.ChatAttention
import app.lody.android.home.ChatListModel
import app.lody.android.home.Countdown
import app.lody.android.runtime.CatalogSnapshot
import app.lody.android.runtime.StatusClock
import app.lody.android.runtime.StatusTier
import app.lody.android.runtime.StatusViewRow
import java.net.URI
import java.net.URLDecoder
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.abs

enum class TodayTodo(val wire: String) {
    Todo("todo"),
    Done("done");

    companion object {
        fun fromWire(value: String?): TodayTodo? = when (value) {
            "todo" -> Todo
            "done" -> Done
            else -> null
        }
    }
}

enum class TodaySyncStatus(val wire: String) {
    Idle("idle"),
    Syncing("syncing"),
    Live("live"),
    Offline("offline");

    companion object {
        fun fromWire(value: String?): TodaySyncStatus = when (value) {
            "syncing" -> Syncing
            "live" -> Live
            "offline" -> Offline
            else -> Idle
        }
    }
}

data class TodayMentionRef(
    val start: Int,
    val kind: String,
    val id: String,
)

data class TodayNodeRow(
    val id: String,
    val parentId: String?,
    val depth: Int,
    val text: String,
    val mentions: List<TodayMentionRef>,
    val collapsed: Boolean,
    val hasChildren: Boolean,
    val descendantCount: Int,
    val todo: TodayTodo? = null,
    val kind: TodayNodeKind = TodayNodeKind.Text,
    /** Code blocks: lowercase fence language, may be empty. */
    val lang: String? = null,
    val image: TodayImageRef? = null,
    /** Table rows: the structured grid; `text` keeps its GFM projection. */
    val table: TodayGfmTable? = null,
) {
    val isEmptyLeaf: Boolean
        get() = text.trim().isEmpty() && !hasChildren && todo == null && image == null && kind == TodayNodeKind.Text
}

sealed interface TodayFocusTarget {
    data class Caret(val nodeId: String, val offset: Int?, val toEnd: Boolean) : TodayFocusTarget
    data class BlockSelect(val nodeIds: List<String>) : TodayFocusTarget
}

data class TodayBreadcrumbItem(
    val id: String,
    val text: String,
    val mentions: List<TodayMentionRef> = emptyList(),
)

data class TodayPageModel(
    val workspaceId: String,
    val userId: String,
    val date: String,
    val visible: List<TodayNodeRow>,
    val isEmpty: Boolean,
    val canUndo: Boolean,
    val canRedo: Boolean,
    val syncState: TodaySyncStatus,
    val revision: Int,
    val focusIntent: TodayFocusTarget? = null,
    val snapshotBase64: String? = null,
)

data class TodaySubtreeModel(
    val workspaceId: String,
    val userId: String,
    val date: String,
    val rootId: String,
    val exists: Boolean,
    val root: TodayNodeRow?,
    val breadcrumbs: List<TodayBreadcrumbItem>,
    val visible: List<TodayNodeRow>,
    val isEmpty: Boolean,
    val canUndo: Boolean,
    val canRedo: Boolean,
    val syncState: TodaySyncStatus,
    val revision: Int,
)

data class TodayCommandOutcome(
    val changed: Boolean,
    val page: TodayPageModel,
    val otherPage: TodayPageModel? = null,
)

data class TodayExtractOutput(
    val fragmentsJson: String,
    val markdown: String,
    val markdownWithAncestors: String? = null,
)

data class TodayAppendResult(
    val nodeId: String,
    val snapshotBase64: String? = null,
)

enum class TodayPasteKind(val wire: String) {
    PageStart("page-start"),
    PageEnd("page-end"),
    After("after"),
    Text("text"),
}

sealed interface TodayCommandInput {
    data class SetSelection(
        val nodeId: String? = null,
        val anchor: Int? = null,
        val focus: Int? = null,
        val blockSelect: List<String>? = null,
    ) : TodayCommandInput

    data class EditText(
        val nodeId: String,
        val text: String,
        val mentions: List<TodayMentionRef>,
        val caretOffset: Int? = null,
    ) : TodayCommandInput

    data class InsertFirst(val text: String? = null, val parentId: String? = null) : TodayCommandInput
    data class Split(val nodeId: String, val offset: Int, val intoChildren: Boolean? = null) : TodayCommandInput
    data class EnterOnEmpty(val nodeId: String, val within: String? = null) : TodayCommandInput
    data class MergeWithPrevious(val nodeId: String, val within: String? = null) : TodayCommandInput
    data class MergeWithNext(val nodeId: String, val within: String? = null) : TodayCommandInput
    data class Indent(val ids: List<String>) : TodayCommandInput
    data class Outdent(val ids: List<String>, val within: String? = null) : TodayCommandInput
    data class MoveUp(val ids: List<String>) : TodayCommandInput
    data class MoveDown(val ids: List<String>) : TodayCommandInput
    data class MoveAcross(
        val ids: List<String>,
        val targetDate: String,
        val parentId: String? = null,
        val index: Int? = null,
        val within: String? = null,
    ) : TodayCommandInput
    data class MoveTo(val ids: List<String>, val parentId: String?, val index: Int) : TodayCommandInput
    data class CycleTodo(val ids: List<String>) : TodayCommandInput
    data class SetTodo(val ids: List<String>, val state: String) : TodayCommandInput
    data class SetCollapsed(val nodeId: String, val collapsed: Boolean) : TodayCommandInput
    data class DeleteNodes(val ids: List<String>, val within: String? = null) : TodayCommandInput
    data class InsertMention(
        val nodeId: String,
        val offset: Int,
        val deleteCount: Int,
        val kind: String,
        val id: String,
    ) : TodayCommandInput

    data class InsertMentionNode(
        val parentId: String?,
        val index: Int,
        val kind: String,
        val id: String,
    ) : TodayCommandInput

    data class ConvertToMention(
        val nodeId: String,
        val kind: String,
        val id: String,
        val expectedText: String,
        val expectedMentions: List<TodayMentionRef>,
    ) : TodayCommandInput

    data class PasteText(
        val positionKind: TodayPasteKind,
        val nodeId: String? = null,
        val offset: Int? = null,
        val text: String,
    ) : TodayCommandInput

    data class PasteFragments(
        val positionKind: TodayPasteKind,
        val nodeId: String? = null,
        val offset: Int? = null,
        val fragmentsJson: String,
    ) : TodayCommandInput

    data object Undo : TodayCommandInput
    data object Redo : TodayCommandInput
}

/**
 * Backspace at the start of a node: a to-do (open or done) first turns back
 * into plain text; only a plain node merges into the previous visible node.
 */
fun todayBackspaceAtStartCommand(row: TodayNodeRow, within: String? = null): TodayCommandInput =
    if (row.todo != null) {
        TodayCommandInput.SetTodo(listOf(row.id), "none")
    } else {
        TodayCommandInput.MergeWithPrevious(row.id, within = within)
    }

/** 1:1 compact outline metrics (`r = 16 + depth * 18` dp) matching iOS TodayIndentMetrics. */
object TodayIndentMetrics {
    const val HORIZONTAL_PADDING_DP = 16f
    const val INDENT_STEP_DP = 18f
    const val TRAILING_PADDING_DP = 16f
    const val TREE_VISUAL_SIZE_DP = 14f
    const val TREE_BULLET_SIZE_DP = 6f
    const val TODO_VISUAL_SIZE_DP = 18f
    const val HIT_SLOT_HEIGHT_DP = 40f
    const val SINGLE_LINE_ROW_HEIGHT_DP = 36f
    const val ROW_VERTICAL_PADDING_DP = 5f
    const val MARKER_CENTER_Y_DP = 18f

    fun indentDp(depth: Int): Float = if (depth <= 0) 0f else depth * INDENT_STEP_DP

    /** Visual left edge `r = 16 + depth * 18` (aligns flush with the date heading at depth 0). */
    fun rowOriginXDp(depth: Int): Float = HORIZONTAL_PADDING_DP + indentDp(depth)

    /** Geometric center X of the Column 1 tree marker (`r + 7`). */
    fun treeCenterXDp(depth: Int): Float = rowOriginXDp(depth) + 7f

    /** Invisible expanded hit target for the Column 1 tree slot (stops 8 dp short of screen edge at depth 0). */
    fun treeHitRangeDp(depth: Int): Pair<Float, Float> {
        val r = rowOriginXDp(depth)
        val minX = if (depth <= 0) r - 8f else r - 12f
        val maxX = r + 16f
        return minX to (maxX - minX)
    }

    /** Visual leading X of the 18x18 dp Column 2 todo checkbox (`r + 20`). */
    fun todoVisualLeadingXDp(depth: Int): Float = rowOriginXDp(depth) + 20f

    /** Invisible expanded hit target for the Column 2 todo checkbox (`[r + 16, r + 46]`). */
    fun todoHitRangeDp(depth: Int): Pair<Float, Float> = (rowOriginXDp(depth) + 16f) to 30f

    /** Leading X of row text content (`r + 20` for regular rows; `r + 46` for todo rows). */
    fun textLeadingXDp(depth: Int, hasTodo: Boolean): Float =
        rowOriginXDp(depth) + if (hasTodo) 46f else 20f

    /** X positions for vertical 1px hierarchy guide lines through parent chevron centers (`r + 7`). */
    fun guidePositionsDp(depth: Int): List<Float> =
        if (depth <= 0) emptyList() else (0 until depth).map { treeCenterXDp(it) }

    /** Converts a horizontal pointer x coordinate (dp) into a clamped outline depth during drag reorder. */
    fun depthForLeadingXDp(xDp: Float, maxDepth: Int): Int {
        if (maxDepth <= 0) return 0
        val relative = (xDp - HORIZONTAL_PADDING_DP).coerceAtLeast(0f)
        var best = 0
        var bestDistance = abs(relative)
        for (candidate in 1..maxDepth) {
            val distance = abs(relative - indentDp(candidate))
            if (distance < bestDistance) {
                bestDistance = distance
                best = candidate
            }
        }
        return best
    }
}

data class TodayDeepLink(
    val workspaceId: String,
    val ownerUserId: String,
    val date: String,
    /** The node to open in Focus view (a Loro TreeID `counter@peer`). */
    val focusNodeId: String? = null,
)

object TodayDateHelper {
    private val ISO = DateTimeFormatter.ISO_LOCAL_DATE

    fun localToday(today: LocalDate = LocalDate.now()): String = today.format(ISO)

    fun format(date: LocalDate): String = date.format(ISO)

    fun parse(raw: String): LocalDate? {
        if (!isValidDate(raw)) return null
        return runCatching { LocalDate.parse(raw, ISO) }.getOrNull()
    }

    fun isValidDate(raw: String): Boolean {
        if (raw.length != 10 || raw[4] != '-' || raw[7] != '-') return false
        val year = raw.substring(0, 4).toIntOrNull() ?: return false
        val month = raw.substring(5, 7).toIntOrNull() ?: return false
        val day = raw.substring(8, 10).toIntOrNull() ?: return false
        if (month !in 1..12 || day !in 1..31) return false
        return runCatching {
            val parsed = LocalDate.of(year, month, day)
            parsed.year == year && parsed.monthValue == month && parsed.dayOfMonth == day
        }.getOrDefault(false)
    }

    fun offset(dateString: String, days: Long): String? = parse(dateString)?.plusDays(days)?.format(ISO)

    fun formatDisplayDate(dateString: String, locale: Locale = Locale.getDefault()): String {
        val date = parse(dateString) ?: return dateString
        val pattern = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
        return date.format(pattern)
    }

    fun formatDisplaySubtitle(dateString: String, locale: Locale = Locale.getDefault()): String {
        val date = parse(dateString) ?: return dateString
        val pattern = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale)
        return date.format(pattern)
    }

    fun encodeURIComponent(value: String): String {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val hex = "0123456789ABCDEF"
        val out = StringBuilder(bytes.size)
        for (b in bytes) {
            val c = b.toInt() and 0xFF
            val unreserved = (c in 0x41..0x5A) || (c in 0x61..0x7A) || (c in 0x30..0x39) ||
                c == 0x2D || c == 0x5F || c == 0x2E || c == 0x21 ||
                c == 0x7E || c == 0x2A || c == 0x27 || c == 0x28 || c == 0x29
            if (unreserved) {
                out.append(c.toChar())
            } else {
                out.append('%')
                out.append(hex[c ushr 4])
                out.append(hex[c and 0x0F])
            }
        }
        return out.toString()
    }

    fun buildLink(workspaceId: String, userId: String, date: String): String =
        "lody://today/${encodeURIComponent(userId)}/$date?workspace=${encodeURIComponent(workspaceId)}"

    fun buildSessionLink(workspaceId: String, sessionId: String): String =
        "lody://session/${encodeURIComponent(sessionId)}?workspace=${encodeURIComponent(workspaceId)}"

    /**
     * Parses a Today link per specs/deep-links.md and the rich-node contract §2:
     * `lody://today/<encodedUserId>/<YYYY-MM-DD>?workspace=<workspaceId>[&focus=<counter@peer>]`, or
     * `https://lody.ai/<workspaceSlug>/today?member=<userId>&date=<YYYY-MM-DD>&workspace=<id>[&focus=…]`
     * (also `*.lody.ai`). Rejects non-canonical percent-encoding, control characters, path traversal,
     * invalid dates, credentials, fragments and unknown or duplicate parameters.
     */
    fun parseDeepLink(raw: String?): TodayDeepLink? {
        if (raw.isNullOrBlank() || raw.length > 8192) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (uri.userInfo != null || uri.port != -1 || uri.fragment != null) return null
        return when {
            uri.scheme.equals("lody", ignoreCase = true) && uri.host.equals("today", ignoreCase = true) -> parseLodyLink(uri)
            uri.scheme.equals("https", ignoreCase = true) && isTrustedWebHost(uri.host) -> parseWebLink(uri)
            else -> null
        }
    }

    private fun parseLodyLink(uri: URI): TodayDeepLink? {
        val rawPath = uri.rawPath?.trimStart('/') ?: return null
        val segments = rawPath.split('/')
        if (segments.size != 2) return null
        val encodedUser = segments[0]
        val date = segments[1]
        if (!isValidDate(date)) return null
        val userId = canonicalEncodedSegment(encodedUser) ?: return null
        val params = queryParams(uri.rawQuery, setOf("workspace", "focus")) ?: return null
        val workspace = params["workspace"] ?: return null
        val focus = params["focus"]?.let { validFocus(it) ?: return null }
        return TodayDeepLink(workspace, userId, date, focus)
    }

    private fun parseWebLink(uri: URI): TodayDeepLink? {
        val segments = uri.rawPath?.trim('/')?.split('/') ?: return null
        if (segments.size != 2 || segments[1] != "today" || validSegment(segments[0]) == null) return null
        val params = queryParams(uri.rawQuery, setOf("member", "date", "workspace", "focus")) ?: return null
        val userId = params["member"] ?: return null
        val date = params["date"]?.takeIf(::isValidDate) ?: return null
        val workspace = params["workspace"] ?: return null
        val focus = params["focus"]?.let { validFocus(it) ?: return null }
        return TodayDeepLink(workspace, userId, date, focus)
    }

    private fun isTrustedWebHost(host: String?): Boolean {
        val normalized = host?.lowercase() ?: return false
        return normalized == "lody.ai" || normalized.endsWith(".lody.ai")
    }

    /** Decoded query parameters, or `null` when one is unknown, duplicated, empty or unsafe. */
    private fun queryParams(rawQuery: String?, allowed: Set<String>): Map<String, String>? {
        if (rawQuery.isNullOrEmpty()) return null
        val out = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) return null
            val key = pair.substring(0, eq)
            if (key !in allowed || key in out) return null
            out[key] = validSegment(pair.substring(eq + 1)) ?: return null
        }
        return out
    }

    private val TREE_ID = Regex("^[0-9]{1,10}@[0-9]{1,20}$")

    private fun validFocus(raw: String): String? = raw.takeIf { TREE_ID.matches(it) }

    private fun canonicalEncodedSegment(raw: String): String? {
        if (raw.isEmpty() || '+' in raw) return null
        val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrNull() ?: return null
        if (decoded.isEmpty() || decoded == "." || decoded == "..") return null
        if (decoded.any { it.code < 32 || it.code == 127 || it == '/' || it == '\\' }) return null
        if (encodeURIComponent(decoded) != raw) return null
        return decoded
    }

    private fun validSegment(raw: String): String? {
        if (raw.isEmpty() || '+' in raw) return null
        val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrNull() ?: return null
        if (decoded.isEmpty() || decoded == "." || decoded == "..") return null
        if (decoded.any { it.code < 32 || it.code == 127 || it == '/' || it == '\\' }) return null
        return decoded
    }
}

sealed interface TodaySessionStatus {
    data object Waiting : TodaySessionStatus
    data object Running : TodaySessionStatus
    data class Later(val countdown: String) : TodaySessionStatus
    data object SettledOrArchived : TodaySessionStatus
    data object Unread : TodaySessionStatus
    data object Idle : TodaySessionStatus
    data object Missing : TodaySessionStatus
}

data class TodayResolvedSession(
    val id: String,
    val title: String,
    val status: TodaySessionStatus,
    val isAccessible: Boolean,
    val isUnread: Boolean,
    val statusRow: StatusViewRow?,
)

/**
 * Resolves live conversation mention status by reusing CatalogSnapshot, StatusViewLayout, StatusClock,
 * and ChatListModel — matching specs/today-outline.md priority table without deriving independent state.
 */
object TodaySessionStatusResolver {
    fun resolve(
        sessionId: String,
        snapshot: CatalogSnapshot?,
        missingTitle: String,
        nowMs: Long = StatusClock.now(),
        formatCountdown: (Long, Long) -> String = ::compactCountdown,
    ): TodayResolvedSession {
        val session = snapshot?.sessions?.firstOrNull { it.id == sessionId }
            ?: return TodayResolvedSession(
                id = sessionId,
                title = missingTitle,
                status = TodaySessionStatus.Missing,
                isAccessible = false,
                isUnread = false,
                statusRow = null,
            )
        val layoutRow = ChatListModel.layoutRow(snapshot, sessionId)
        val attention = ChatListModel.attention(session)
        val unread = layoutRow?.unread ?: (attention == ChatAttention.Unread)

        if (attention == ChatAttention.Waiting) {
            return TodayResolvedSession(session.id, session.title, TodaySessionStatus.Waiting, true, unread, layoutRow)
        }
        if (attention == ChatAttention.Running) {
            return TodayResolvedSession(session.id, session.title, TodaySessionStatus.Running, true, unread, layoutRow)
        }
        val snoozedUntil = layoutRow?.snoozedUntil ?: session.snoozedUntil
        if (snoozedUntil != null && snoozedUntil > nowMs && (layoutRow == null || layoutRow.tier == StatusTier.Later)) {
            val countdown = formatCountdown(snoozedUntil, nowMs)
            return TodayResolvedSession(session.id, session.title, TodaySessionStatus.Later(countdown), true, unread, layoutRow)
        }
        if (session.archived || layoutRow?.tier == StatusTier.Settled || (layoutRow == null && session.settledAt != null)) {
            return TodayResolvedSession(session.id, session.title, TodaySessionStatus.SettledOrArchived, true, false, layoutRow)
        }
        if (unread) {
            return TodayResolvedSession(session.id, session.title, TodaySessionStatus.Unread, true, true, layoutRow)
        }
        return TodayResolvedSession(session.id, session.title, TodaySessionStatus.Idle, true, false, layoutRow)
    }

    internal fun compactCountdown(until: Long, now: Long): String = when (val left = Countdown.of(until, now)) {
        is Countdown.Days -> "${left.value}d"
        is Countdown.Hours -> "${left.value}h"
        is Countdown.Minutes -> "${left.value}m"
        Countdown.Soon, null -> "<1m"
    }
}

/**
 * Pure rich-text helpers for editing Loro node text where each mention is one U+FFFC character.
 * Maps between model offsets and display text offsets, detects `@` / `＠` triggers, and reconciles
 * edits while preserving mention marks.
 */
object TodayRichTextCodec {
    const val MENTION_CHAR = '\uFFFC'
    const val WORD_JOINER = '\u2060'

    data class MentionTrigger(
        val query: String,
        val startOffset: Int,
        val length: Int,
    )

    /** Detects an active `@query` or `＠query` trigger immediately preceding [caretOffset] in model text. */
    fun detectMentionTrigger(text: String, caretOffset: Int): MentionTrigger? {
        val cursor = caretOffset.coerceIn(0, text.length)
        var i = cursor - 1
        while (i >= 0) {
            val ch = text[i]
            if (ch == '@' || ch == '＠') {
                val query = text.substring(i + 1, cursor)
                if (query.any { it == '\n' || it == '\r' || it == MENTION_CHAR }) return null
                return MentionTrigger(query = query, startOffset = i, length = cursor - i)
            }
            if (ch.isWhitespace() || ch == MENTION_CHAR) return null
            i -= 1
        }
        return null
    }

    /**
     * Reconciles a text change from [oldText]/[oldMentions] to [newText] using minimal common prefix/suffix,
     * shifting surviving mentions and dropping mentions whose U+FFFC was removed.
     */
    fun reconcileMentions(
        oldText: String,
        oldMentions: List<TodayMentionRef>,
        newText: String,
    ): List<TodayMentionRef> {
        if (oldMentions.isEmpty()) return emptyList()
        val oldLen = oldText.length
        val newLen = newText.length
        val minLen = minOf(oldLen, newLen)
        var prefix = 0
        while (prefix < minLen && oldText[prefix] == newText[prefix]) prefix += 1
        var suffix = 0
        while (suffix < minLen - prefix && oldText[oldLen - 1 - suffix] == newText[newLen - 1 - suffix]) suffix += 1
        val delta = newLen - oldLen
        val deletedEnd = oldLen - suffix
        val out = ArrayList<TodayMentionRef>(oldMentions.size)
        for (mention in oldMentions) {
            val nextStart = when {
                mention.start < prefix -> mention.start
                mention.start >= deletedEnd -> mention.start + delta
                else -> -1
            }
            if (nextStart in 0 until newLen && newText[nextStart] == MENTION_CHAR) {
                out.add(mention.copy(start = nextStart))
            }
        }
        return out.sortedBy { it.start }
    }

    /** Returns the mention located at [offset] if [text] has U+FFFC there. */
    fun mentionAt(text: String, mentions: List<TodayMentionRef>, offset: Int): TodayMentionRef? {
        if (offset !in text.indices || text[offset] != MENTION_CHAR) return null
        return mentions.firstOrNull { it.start == offset }
    }

    /** Builds visible stream dates: anchorDate on top, then earlier non-empty registered dates (newest first). */
    fun buildStreamDates(
        anchorDate: String,
        registeredDates: Set<String>,
        pages: Map<String, TodayPageModel>,
    ): List<String> {
        val result = ArrayList<String>()
        result.add(anchorDate)
        val candidates = registeredDates.filter { it < anchorDate }.sortedDescending()
        for (date in candidates) {
            val page = pages[date]
            if (page != null && page.isEmpty && page.syncState == TodaySyncStatus.Live) continue
            result.add(date)
        }
        return result
    }
}
