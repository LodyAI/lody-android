package app.lody.android.chat.genui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.Icon
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.lody.android.designsystem.LodyColors
import app.lody.android.designsystem.LodyInlinePillStyles
import app.lody.android.designsystem.withInlinePill
import kotlin.math.max

/**
 * Pure-Kotlin strict parser for inline leaf GenUI tags (`<Icon ... />` and `<Badge ...>text</Badge>`)
 * inside ordinary Markdown prose. Mirrors Web `remark-genui-inline` and iOS `GenuiInlineMarkdown`:
 * accepts ONLY literal string, finite number, or boolean props (never expressions, spreads, or
 * nested markup) so non-matching tags remain untouched.
 */
internal object GenuiInlineMarkdown {
    sealed interface Segment {
        data class Plain(val text: String) : Segment
        data class InlineIcon(val name: String, val size: Double, val color: String?) : Segment
        data class InlineBadge(val text: String, val tone: GenuiBadgeTone) : Segment
        data class InlineProgress(
            val value: Double,
            val max: Double,
            val tone: GenuiVisualTone,
            val indeterminate: Boolean = false,
        ) : Segment
    }

    private val PropPattern = Regex(
        """([A-Za-z][A-Za-z0-9_-]*)(?:\s*=\s*(?:"([^"]*)"|'([^']*)'|\{\s*("([^"]*)"|'([^']*)'|(true|false)|(-?\d+(?:\.\d+)?))\s*\}))?""",
    )

    fun mayContainInlineTag(text: String): Boolean =
        text.contains("<Icon") || text.contains("<Badge") || text.contains("<Progress")

    /**
     * Parses a single opening or self-closing `<Icon ... />` or `<Badge ...>` tag with strict
     * literal-only props. Returns `null` on expressions, spreads, unknown tags, or malformed syntax.
     */
    fun parseOpenTag(raw: String): Pair<GenuiInlineTag, Boolean>? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith('<') || !trimmed.endsWith('>')) return null
        val selfClosing = trimmed.endsWith("/>")
        val inner = trimmed.substring(1, trimmed.length - if (selfClosing) 2 else 1).trim()
        if (inner.isEmpty()) return null
        val spaceIdx = inner.indexOfFirst { it.isWhitespace() }
        val tag = if (spaceIdx < 0) inner else inner.substring(0, spaceIdx)
        if (tag !in GenuiCatalog.inlineLeafTags) return null
        val attrStr = if (spaceIdx < 0) "" else inner.substring(spaceIdx).trim()
        val props = parseLiteralProps(attrStr) ?: return null
        return GenuiInlineTag(tag = tag, props = props, selfClosing = selfClosing) to selfClosing
    }

    internal fun parseLiteralProps(attrStr: String): Map<String, GenuiValue>? {
        if (attrStr.isEmpty()) return emptyMap()
        val props = LinkedHashMap<String, GenuiValue>()
        var pos = 0
        val len = attrStr.length
        while (pos < len) {
            while (pos < len && attrStr[pos].isWhitespace()) pos++
            if (pos >= len) break
            val match = PropPattern.matchAt(attrStr, pos) ?: return null
            val name = match.groupValues[1]
            val value: GenuiValue = when {
                match.groups[2] != null -> GenuiValue.Text(match.groupValues[2])
                match.groups[3] != null -> GenuiValue.Text(match.groupValues[3])
                match.groups[5] != null -> GenuiValue.Text(match.groupValues[5])
                match.groups[6] != null -> GenuiValue.Text(match.groupValues[6])
                match.groups[7] != null -> GenuiValue.Bool(match.groupValues[7] == "true")
                match.groups[8] != null -> {
                    val parsed = match.groupValues[8].toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
                    GenuiValue.Number(parsed)
                }
                match.value == name -> GenuiValue.Bool(true)
                else -> return null
            }
            props[name] = value
            pos = match.range.last + 1
            if (pos < len && !attrStr[pos].isWhitespace()) return null
        }
        return props
    }

    /**
     * Splits a plain-text prose slice containing `<Icon ... />` or `<Badge ...>text</Badge>` into
     * ordered segments. Any tag with expressions, nested `<`, or non-catalog name stays literal text.
     */
    fun tokenize(text: String): List<Segment> {
        if (!mayContainInlineTag(text)) return listOf(Segment.Plain(text))
        val out = ArrayList<Segment>()
        var cursor = 0
        var plainStart = 0

        fun flushPlain(end: Int) {
            if (end > plainStart) out.add(Segment.Plain(text.substring(plainStart, end)))
        }

        while (cursor < text.length) {
            val lt = text.indexOf('<', cursor)
            if (lt < 0) break
            val isIcon = text.startsWith("<Icon", lt) && lt + 5 < text.length && (text[lt + 5].isWhitespace() || text[lt + 5] == '/' || text[lt + 5] == '>')
            val isBadge = text.startsWith("<Badge", lt) && lt + 6 < text.length && (text[lt + 6].isWhitespace() || text[lt + 6] == '/' || text[lt + 6] == '>')
            val isProgress = text.startsWith("<Progress", lt) && lt + 9 < text.length && (text[lt + 9].isWhitespace() || text[lt + 9] == '/' || text[lt + 9] == '>')
            if (!isIcon && !isBadge && !isProgress) {
                cursor = lt + 1
                continue
            }
            val gt = text.indexOf('>', lt + 1)
            if (gt < 0) break
            val openRaw = text.substring(lt, gt + 1)
            val parsed = parseOpenTag(openRaw)
            if (parsed == null) {
                cursor = lt + 1
                continue
            }
            val (inlineTag, selfClosing) = parsed
            if (inlineTag.tag == "Icon" && selfClosing) {
                val iconName = inlineTag.props.genuiString("name")
                if (GenuiIconRegistry.resolve(iconName) != null) {
                    flushPlain(lt)
                    out.add(
                        Segment.InlineIcon(
                            name = iconName,
                            size = inlineTag.props.genuiNumber("size", 14.0).coerceIn(10.0, 28.0),
                            color = inlineTag.props.genuiOptionalString("color"),
                        ),
                    )
                    cursor = gt + 1
                    plainStart = cursor
                    continue
                }
            } else if (inlineTag.tag == "Progress" && selfClosing) {
                val maxVal = max(0.0001, inlineTag.props.genuiNumber("max", 100.0))
                val indeterminate = inlineTag.props.genuiBool("indeterminate", false) ||
                    !inlineTag.props.containsKey("value")
                val value = inlineTag.props.genuiNumber("value", 0.0).coerceIn(0.0, maxVal)
                val tone = GenuiVisualTone.parse(inlineTag.props.genuiOptionalString("tone"), GenuiVisualTone.Accent)
                flushPlain(lt)
                out.add(Segment.InlineProgress(value = value, max = maxVal, tone = tone, indeterminate = indeterminate))
                cursor = gt + 1
                plainStart = cursor
                continue
            } else if (inlineTag.tag == "Badge" && !selfClosing) {
                val closeTag = "</Badge>"
                val closeIdx = text.indexOf(closeTag, gt + 1)
                if (closeIdx > gt) {
                    val body = text.substring(gt + 1, closeIdx)
                    if ('<' !in body && '>' !in body) {
                        flushPlain(lt)
                        out.add(
                            Segment.InlineBadge(
                                text = body,
                                tone = GenuiBadgeTone.parse(inlineTag.props.genuiOptionalString("tone")),
                            ),
                        )
                        cursor = closeIdx + closeTag.length
                        plainStart = cursor
                        continue
                    }
                }
            }
            cursor = lt + 1
        }
        flushPlain(text.length)
        return out
    }

    /** Appends tokenized inline GenUI segments into [builder] and registers any icon placeholders in [inlineContent]. */
    fun appendTokenized(
        builder: AnnotatedString.Builder,
        text: String,
        colors: LodyColors,
        inlineContent: MutableMap<String, InlineTextContent>,
        idPrefix: String,
    ) {
        val segments = tokenize(text)
        var idx = 0
        for (segment in segments) {
            when (segment) {
                is Segment.Plain -> builder.append(segment.text)
                is Segment.InlineIcon -> {
                    val vector = GenuiIconRegistry.resolve(segment.name) ?: continue
                    val id = "$idPrefix-${idx++}"
                    val tint = genuiIconTintColor(segment.color, colors)
                    inlineContent[id] = InlineTextContent(
                        Placeholder(segment.size.sp, segment.size.sp, PlaceholderVerticalAlign.TextCenter),
                    ) {
                        Icon(vector, contentDescription = null, tint = tint, modifier = Modifier.size(segment.size.dp))
                    }
                    builder.appendInlineContent(id, " ")
                }
                is Segment.InlineProgress -> {
                    val id = "$idPrefix-${idx++}"
                    val fraction = (segment.value / max(0.0001, segment.max)).toFloat().coerceIn(0f, 1f)
                    val fillColor = when (segment.tone) {
                        GenuiVisualTone.Neutral -> colors.textSecondary
                        GenuiVisualTone.Success -> colors.successDefault
                        GenuiVisualTone.Warning -> colors.warningDefault
                        GenuiVisualTone.Danger -> colors.dangerDefault
                        GenuiVisualTone.Accent -> colors.accentDefault
                    }
                    inlineContent[id] = InlineTextContent(
                        Placeholder(56.sp, 10.sp, PlaceholderVerticalAlign.TextCenter),
                    ) {
                        Box(
                            modifier = Modifier.width(56.dp).height(10.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(colors.fillSecondary)
                                    .border(0.5.dp, colors.borderSubtle, RoundedCornerShape(3.dp)),
                            ) {
                                if (segment.indeterminate) {
                                    val transition = rememberInfiniteTransition(label = "inlineProgress")
                                    val shift by transition.animateFloat(
                                        initialValue = -0.15f,
                                        targetValue = 0.72f,
                                        animationSpec = infiniteRepeatable(
                                            animation = tween(durationMillis = 1100, easing = LinearEasing),
                                            repeatMode = RepeatMode.Reverse,
                                        ),
                                        label = "inlineProgressShift",
                                    )
                                    Box(
                                        modifier = Modifier
                                            .offset(x = (56f * shift).dp)
                                            .fillMaxWidth(0.42f)
                                            .fillMaxHeight()
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(fillColor),
                                    )
                                } else if (fraction > 0f) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(fraction)
                                            .fillMaxHeight()
                                            .clip(RoundedCornerShape(3.dp))
                                            .background(fillColor),
                                    )
                                }
                            }
                        }
                    }
                    builder.appendInlineContent(id, " ")
                }
                is Segment.InlineBadge -> {
                    if (segment.text.isNotEmpty()) {
                        val (bg, fg) = genuiBadgeColors(segment.tone, colors)
                        builder.withInlinePill(
                            spanStyle = SpanStyle(
                                color = fg,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 0.85.em,
                            ),
                            pillStyle = LodyInlinePillStyles.inlineBadge(fill = bg),
                        ) {
                            append(segment.text)
                        }
                    }
                }
            }
        }
    }
}
