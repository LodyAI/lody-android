package app.lody.android.chat.genui

import androidx.compose.runtime.Immutable
import kotlin.math.abs
import kotlin.math.floor
import org.json.JSONArray
import org.json.JSONObject

/** Evaluated values crossing the QuickJS GenUI bridge wire format. */
@Immutable
internal sealed interface GenuiValue {
    data object Undefined : GenuiValue
    data object Null : GenuiValue
    data class Bool(val value: Boolean) : GenuiValue
    data class Number(val value: Double) : GenuiValue
    data class Text(val value: String) : GenuiValue
    data class Array(val items: List<GenuiValue>) : GenuiValue
    data class Obj(val fields: Map<String, GenuiValue>) : GenuiValue
    data class Element(
        val tag: String,
        val props: Map<String, GenuiValue>,
        val children: List<GenuiValue>,
    ) : GenuiValue
    data class FunctionRef(val generation: Int, val index: Int) : GenuiValue
}

@Immutable
internal data class GenuiDiagnostic(
    val phase: String,
    val message: String,
    val offset: Int? = null,
)

@Immutable
internal data class GenuiMountResult(
    val generation: Int,
    val fatal: Boolean,
    val nodes: List<GenuiRenderedNode>,
    val diagnostics: List<GenuiDiagnostic>,
    val intervals: List<Int?> = emptyList(),
)

@Immutable
internal data class GenuiInvokeResult(
    val prompts: List<String>,
    val changed: Boolean,
    val copies: List<String> = emptyList(),
    val effects: List<GenuiHostEffect> = emptyList(),
)

@Immutable
internal data class GenuiInvokeAndMountResult(
    val prompts: List<String>,
    val changed: Boolean,
    val tree: GenuiMountResult?,
    val copies: List<String> = emptyList(),
    val effects: List<GenuiHostEffect> = emptyList(),
)

@Immutable
internal data class GenuiTickResult(
    val changed: Boolean,
    val tree: GenuiMountResult?,
)

@Immutable
internal data class GenuiInlineTag(
    val tag: String,
    val props: Map<String, GenuiValue>,
    val selfClosing: Boolean,
)

@Immutable
internal data class GenuiFence(
    val source: String,
    val closed: Boolean,
)

/** Renderable tree after flattening `#fragment`, nested arrays, and absent children. */
@Immutable
internal sealed interface GenuiRenderedNode {
    data class Text(val text: String) : GenuiRenderedNode
    data class Element(
        val tag: String,
        val props: Map<String, GenuiValue>,
        val children: List<GenuiRenderedNode>,
    ) : GenuiRenderedNode

    val plainText: String
        get() = when (this) {
            is Text -> text
            is Element -> children.joinToString(separator = "") { it.plainText }
        }
}

internal object GenuiNumberFormat {
    fun format(value: Double): String {
        if (!value.isFinite()) return value.toString()
        if (value == 0.0) return "0"
        if (floor(value) == value && abs(value) < 9_007_199_254_740_992.0) {
            return value.toLong().toString()
        }
        return value.toString()
    }
}

internal object GenuiRenderedTree {
    fun nodes(from: List<GenuiValue>): List<GenuiRenderedNode> {
        val out = ArrayList<GenuiRenderedNode>(from.size)
        for (value in from) collect(value, out)
        return out
    }

    private fun collect(value: GenuiValue, out: MutableList<GenuiRenderedNode>) {
        when (value) {
            GenuiValue.Undefined, GenuiValue.Null, is GenuiValue.Bool -> Unit
            is GenuiValue.Text -> if (value.value.isNotEmpty()) out.add(GenuiRenderedNode.Text(value.value))
            is GenuiValue.Number -> out.add(GenuiRenderedNode.Text(GenuiNumberFormat.format(value.value)))
            is GenuiValue.Array -> for (item in value.items) collect(item, out)
            is GenuiValue.Element -> {
                val children = nodes(value.children)
                if (value.tag == "#fragment") {
                    out.addAll(children)
                } else {
                    out.add(GenuiRenderedNode.Element(value.tag, value.props, children))
                }
            }
            is GenuiValue.Obj, is GenuiValue.FunctionRef -> Unit
        }
    }
}

internal object GenuiWireCodec {
    fun decodeMount(rawJson: String): GenuiMountResult? = runCatching {
        val obj = JSONObject(rawJson)
        decodeMountObject(obj)
    }.getOrNull()

    fun decodeInvoke(rawJson: String): GenuiInvokeResult = runCatching {
        val obj = JSONObject(rawJson)
        val prompts = decodeStringList(obj.optJSONArray("prompts"))
        val copies = decodeStringList(obj.optJSONArray("copies"))
        val effects = decodeEffects(obj.optJSONArray("effects"), prompts, copies)
        GenuiInvokeResult(
            prompts = prompts,
            changed = obj.optBoolean("changed", false),
            copies = copies,
            effects = effects,
        )
    }.getOrDefault(GenuiInvokeResult(emptyList(), changed = false))

    fun decodeInvokeAndMount(rawJson: String): GenuiInvokeAndMountResult = runCatching {
        val obj = JSONObject(rawJson)
        val treeObj = obj.optJSONObject("tree")
        val prompts = decodeStringList(obj.optJSONArray("prompts"))
        val copies = decodeStringList(obj.optJSONArray("copies"))
        val effects = decodeEffects(obj.optJSONArray("effects"), prompts, copies)
        GenuiInvokeAndMountResult(
            prompts = prompts,
            changed = obj.optBoolean("changed", false),
            tree = treeObj?.let(::decodeMountObject),
            copies = copies,
            effects = effects,
        )
    }.getOrDefault(GenuiInvokeAndMountResult(emptyList(), changed = false, tree = null))

    fun decodeTick(rawJson: String): GenuiTickResult = runCatching {
        val obj = JSONObject(rawJson)
        val treeObj = obj.optJSONObject("tree")
        GenuiTickResult(
            changed = obj.optBoolean("changed", false),
            tree = treeObj?.let(::decodeMountObject),
        )
    }.getOrDefault(GenuiTickResult(changed = false, tree = null))

    fun decodeInlineTag(rawJson: String?): GenuiInlineTag? {
        if (rawJson.isNullOrBlank()) return null
        return runCatching {
            val obj = JSONObject(rawJson)
            val tag = obj.optString("tag").takeIf { it.isNotEmpty() } ?: return@runCatching null
            val rawProps = obj.optJSONObject("props")
            val props = LinkedHashMap<String, GenuiValue>()
            if (rawProps != null) {
                val keys = rawProps.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    props[key] = decodeValue(rawProps.opt(key))
                }
            }
            GenuiInlineTag(
                tag = tag,
                props = props,
                selfClosing = obj.optBoolean("selfClosing", true),
            )
        }.getOrNull()
    }

    fun encodeArgs(args: List<Any?>): String {
        val array = JSONArray()
        for (arg in args) array.put(encodeArgValue(arg))
        return array.toString()
    }

    private fun encodeArgValue(arg: Any?): Any = when (arg) {
        null -> JSONObject.NULL
        is Boolean -> arg
        is Int -> arg
        is Long -> arg
        is Float -> if (arg.isFinite()) arg.toDouble() else JSONObject.NULL
        is Double -> if (arg.isFinite()) arg else JSONObject.NULL
        is String -> arg
        is Map<*, *> -> JSONObject().apply {
            for ((k, v) in arg) {
                if (k is String) put(k, encodeArgValue(v))
            }
        }
        is Iterable<*> -> JSONArray().apply {
            for (item in arg) put(encodeArgValue(item))
        }
        else -> arg.toString()
    }

    private fun decodeMountObject(obj: JSONObject): GenuiMountResult {
        val rawNodes = obj.optJSONArray("nodes")
        val values = ArrayList<GenuiValue>(rawNodes?.length() ?: 0)
        if (rawNodes != null) {
            for (i in 0 until rawNodes.length()) {
                values.add(decodeValue(rawNodes.opt(i)))
            }
        }
        val rawDiagnostics = obj.optJSONArray("diagnostics")
        val diagnostics = ArrayList<GenuiDiagnostic>(rawDiagnostics?.length() ?: 0)
        if (rawDiagnostics != null) {
            for (i in 0 until rawDiagnostics.length()) {
                val diag = rawDiagnostics.optJSONObject(i) ?: continue
                diagnostics.add(
                    GenuiDiagnostic(
                        phase = diag.optString("phase", "eval"),
                        message = diag.optString("message", ""),
                        offset = if (diag.has("offset") && !diag.isNull("offset")) diag.optInt("offset") else null,
                    ),
                )
            }
        }
        return GenuiMountResult(
            generation = obj.optInt("generation", 0),
            fatal = obj.optBoolean("fatal", false),
            nodes = GenuiRenderedTree.nodes(values),
            diagnostics = diagnostics,
            intervals = decodeIntervals(obj.optJSONArray("intervals")),
        )
    }

    private fun decodeIntervals(array: JSONArray?): List<Int?> {
        if (array == null || array.length() == 0) return emptyList()
        val out = ArrayList<Int?>(array.length())
        for (i in 0 until array.length()) {
            if (array.isNull(i)) {
                out.add(null)
            } else {
                val raw = array.optInt(i, -1)
                out.add(raw.takeIf { it > 0 })
            }
        }
        return out
    }

    private fun decodeEffects(
        array: JSONArray?,
        fallbackPrompts: List<String>,
        fallbackCopies: List<String>,
    ): List<GenuiHostEffect> {
        if (array == null || array.length() == 0) {
            if (fallbackPrompts.isEmpty() && fallbackCopies.isEmpty()) return emptyList()
            val synthetic = ArrayList<GenuiHostEffect>(fallbackPrompts.size + fallbackCopies.size)
            for (p in fallbackPrompts) synthetic.add(GenuiHostEffect.SendPrompt(p))
            for (c in fallbackCopies) synthetic.add(GenuiHostEffect.Copy(c))
            return synthetic
        }
        val out = ArrayList<GenuiHostEffect>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            when (item.optString("type")) {
                "sendPrompt" -> out.add(GenuiHostEffect.SendPrompt(item.optString("prompt", "")))
                "fillPrompt" -> out.add(GenuiHostEffect.FillPrompt(item.optString("text", "")))
                "copy" -> out.add(GenuiHostEffect.Copy(item.optString("text", "")))
                "openFile" -> out.add(
                    GenuiHostEffect.OpenFile(
                        path = item.optString("path", ""),
                        line = if (item.has("line") && !item.isNull("line")) item.optInt("line") else null,
                        endLine = if (item.has("endLine") && !item.isNull("endLine")) item.optInt("endLine") else null,
                    ),
                )
                "openSession" -> out.add(GenuiHostEffect.OpenSession(item.optString("target", "")))
                "openToday" -> out.add(
                    GenuiHostEffect.OpenToday(
                        target = if (item.has("target") && !item.isNull("target")) item.optString("target") else null,
                        date = if (item.has("date") && !item.isNull("date")) item.optString("date") else null,
                        focus = if (item.has("focus") && !item.isNull("focus")) item.optString("focus") else null,
                        userId = if (item.has("userId") && !item.isNull("userId")) item.optString("userId") else null,
                    ),
                )
                "downloadText" -> out.add(
                    GenuiHostEffect.DownloadText(
                        filename = item.optString("filename", ""),
                        content = item.optString("content", ""),
                    ),
                )
                "toast" -> out.add(
                    GenuiHostEffect.Toast(
                        message = item.optString("message", ""),
                        tone = GenuiToastTone.parse(
                            if (item.has("tone") && !item.isNull("tone")) item.optString("tone") else null,
                        ),
                    ),
                )
            }
        }
        return out
    }

    private fun decodeStringList(array: JSONArray?): List<String> {
        if (array == null || array.length() == 0) return emptyList()
        val out = ArrayList<String>(array.length())
        for (i in 0 until array.length()) {
            out.add(array.optString(i, ""))
        }
        return out
    }

    internal fun decodeValue(raw: Any?): GenuiValue {
        if (raw == null || raw === JSONObject.NULL) return GenuiValue.Null
        return when (raw) {
            is Boolean -> GenuiValue.Bool(raw)
            is Int -> GenuiValue.Number(raw.toDouble())
            is Long -> GenuiValue.Number(raw.toDouble())
            is Float -> GenuiValue.Number(raw.toDouble())
            is Double -> GenuiValue.Number(raw)
            is Number -> GenuiValue.Number(raw.toDouble())
            is String -> GenuiValue.Text(raw)
            is JSONArray -> {
                val items = ArrayList<GenuiValue>(raw.length())
                for (i in 0 until raw.length()) items.add(decodeValue(raw.opt(i)))
                GenuiValue.Array(items)
            }
            is JSONObject -> decodeTaggedObject(raw)
            else -> GenuiValue.Text(raw.toString())
        }
    }

    private fun decodeTaggedObject(obj: JSONObject): GenuiValue {
        if (obj.has("e")) {
            val tag = obj.optString("e")
            val rawProps = obj.optJSONObject("p")
            val props = LinkedHashMap<String, GenuiValue>()
            if (rawProps != null) {
                val keys = rawProps.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    props[key] = decodeValue(rawProps.opt(key))
                }
            }
            val rawChildren = obj.optJSONArray("c")
            val children = ArrayList<GenuiValue>(rawChildren?.length() ?: 0)
            if (rawChildren != null) {
                for (i in 0 until rawChildren.length()) children.add(decodeValue(rawChildren.opt(i)))
            }
            return GenuiValue.Element(tag = tag, props = props, children = children)
        }
        if (obj.has("f")) {
            val pair = obj.optJSONArray("f")
            if (pair != null && pair.length() == 2) {
                return GenuiValue.FunctionRef(pair.optInt(0), pair.optInt(1))
            }
        }
        if (obj.has("n")) {
            return when (obj.optString("n")) {
                "Infinity" -> GenuiValue.Number(Double.POSITIVE_INFINITY)
                "-Infinity" -> GenuiValue.Number(Double.NEGATIVE_INFINITY)
                else -> GenuiValue.Number(Double.NaN)
            }
        }
        if (obj.has("o")) {
            val inner = obj.optJSONObject("o")
            val fields = LinkedHashMap<String, GenuiValue>()
            if (inner != null) {
                val keys = inner.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    fields[key] = decodeValue(inner.opt(key))
                }
            }
            return GenuiValue.Obj(fields)
        }
        val fields = LinkedHashMap<String, GenuiValue>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            fields[key] = decodeValue(obj.opt(key))
        }
        return GenuiValue.Obj(fields)
    }
}

internal enum class GenuiBadgeTone {
    Neutral,
    Success,
    Warning,
    Danger,
    Running,
    ;

    companion object {
        fun parse(raw: String?): GenuiBadgeTone = when (raw?.trim()?.lowercase()) {
            "success" -> Success
            "warning" -> Warning
            "danger", "destructive" -> Danger
            "running", "accent" -> Running
            else -> Neutral
        }
    }
}

internal enum class GenuiVisualTone {
    Neutral,
    Success,
    Warning,
    Danger,
    Accent,
    ;

    companion object {
        fun parse(raw: String?, fallback: GenuiVisualTone = Neutral): GenuiVisualTone = when (raw?.trim()?.lowercase()) {
            "neutral" -> Neutral
            "success" -> Success
            "warning" -> Warning
            "danger", "destructive" -> Danger
            "accent", "running" -> Accent
            else -> fallback
        }
    }
}

internal enum class GenuiSeriesTone {
    Neutral,
    Slate,
    Teal,
    Success,
    Warning,
    Danger,
    Accent,
    ;

    companion object {
        val Defaults = listOf(Slate, Teal, Accent, Warning, Danger)

        fun parse(raw: String?, fallback: GenuiSeriesTone = Slate): GenuiSeriesTone = when (raw?.trim()?.lowercase()) {
            "slate" -> Slate
            "teal" -> Teal
            "neutral" -> Neutral
            "success" -> Success
            "warning" -> Warning
            "danger", "destructive" -> Danger
            "accent", "running" -> Accent
            else -> fallback
        }
    }
}

/**
 * The GenUI component catalog and strict SVG attribute whitelist, matching Web
 * `packages/components/.../genui-catalog.tsx` and iOS `GenuiCatalog.swift`.
 */
internal object GenuiCatalog {
    const val MAX_SOURCE_BYTES = 32 * 1024

    val components: Set<String> = setOf(
        "Card",
        "Grid",
        "Box",
        "Row",
        "Column",
        "Divider",
        "Spacer",
        "Text",
        "Span",
        "List",
        "List:Item",
        "Code",
        "CodeBlock",
        "Diff",
        "Link",
        "Heading",
        "Badge",
        "Progress",
        "Alert",
        "Tabs",
        "Tabs:Panel",
        "Accordion",
        "Accordion:Item",
        "Table",
        "Table:Row",
        "Table:Cell",
        "Stat",
        "Chart",
        "BarChart",
        "Timeline",
        "Flow",
        "Flow:Node",
        "Flow:Arrow",
        "Flow:Split",
        "Icon",
        "Button",
        "Input",
        "NumberField",
        "Textarea",
        "Checkbox",
        "Switch",
        "Select",
        "SegmentedControl",
        "RadioGroup",
        "Radio",
        "Slider",
    )

    val inlineLeafTags: Set<String> = setOf("Icon", "Badge", "Progress")

    const val MOCK_ROOT = "Mock"
    val mockChildren: Set<String> = setOf("Mock:Col", "Mock:Row", "Mock:Box", "Mock:Cell", "Mock:Lines")

    const val SVG_ROOT = "svg"
    val svgChildren: Set<String> = setOf(
        "defs",
        "linearGradient",
        "radialGradient",
        "stop",
        "clipPath",
        "marker",
        "g",
        "rect",
        "circle",
        "ellipse",
        "line",
        "polyline",
        "polygon",
        "path",
        "svg:text",
        "svg:tspan",
    )

    fun isKnown(tag: String): Boolean =
        tag == "#fragment" ||
            tag in components ||
            tag == MOCK_ROOT ||
            tag in mockChildren ||
            tag == SVG_ROOT ||
            tag in svgChildren

    val svgPaint: Set<String> = setOf(
        "color",
        "fill",
        "fill-opacity",
        "fill-rule",
        "stroke",
        "stroke-width",
        "stroke-opacity",
        "stroke-dasharray",
        "stroke-dashoffset",
        "stroke-linecap",
        "stroke-linejoin",
        "stroke-miterlimit",
        "opacity",
        "transform",
        "vector-effect",
        "clip-path",
        "marker-start",
        "marker-mid",
        "marker-end",
        "cursor",
        "pointer-events",
    )

    val svgText: Set<String> = svgPaint + setOf(
        "x",
        "y",
        "dx",
        "dy",
        "rotate",
        "text-anchor",
        "dominant-baseline",
        "font-size",
        "font-weight",
        "font-style",
        "font-family",
        "letter-spacing",
    )

    val svgRootAttributes: Set<String> = svgPaint + setOf(
        "viewBox",
        "view-box",
        "preserveAspectRatio",
        "preserve-aspect-ratio",
        "width",
        "height",
        "role",
        "aria-label",
        "aria-hidden",
    )

    val svgLinearGradient: Set<String> = setOf(
        "id", "x1", "y1", "x2", "y2", "gradientUnits", "gradientTransform", "spreadMethod",
    )
    val svgRadialGradient: Set<String> = setOf(
        "id", "cx", "cy", "r", "fx", "fy", "gradientUnits", "gradientTransform", "spreadMethod",
    )
    val svgStop: Set<String> = setOf("offset", "stop-color", "stop-opacity")
    val svgClipPath: Set<String> = setOf("id", "clipPathUnits")
    val svgMarker: Set<String> = setOf(
        "id", "viewBox", "refX", "refY", "markerWidth", "markerHeight", "orient", "markerUnits",
    )

    val svgRect: Set<String> = svgPaint + setOf("x", "y", "width", "height", "rx", "ry")
    val svgCircle: Set<String> = svgPaint + setOf("cx", "cy", "r")
    val svgEllipse: Set<String> = svgPaint + setOf("cx", "cy", "rx", "ry")
    val svgLine: Set<String> = svgPaint + setOf("x1", "y1", "x2", "y2")
    val svgPoints: Set<String> = svgPaint + setOf("points")
    val svgPath: Set<String> = svgPaint + setOf("d")

    fun svgAllowedAttributes(tag: String): Set<String> = when (tag) {
        "svg" -> svgRootAttributes
        "defs" -> emptySet()
        "linearGradient" -> svgLinearGradient
        "radialGradient" -> svgRadialGradient
        "stop" -> svgStop
        "clipPath" -> svgClipPath
        "marker" -> svgMarker
        "g" -> svgPaint
        "rect" -> svgRect
        "circle" -> svgCircle
        "ellipse" -> svgEllipse
        "line" -> svgLine
        "polyline", "polygon" -> svgPoints
        "path" -> svgPath
        "svg:text", "svg:tspan" -> svgText
        else -> emptySet()
    }
}

private val ClosedGenuiFence = Regex(
    "^(`{3,}|~{3,})[ \\t]*genui[ \\t]*\\r?\\n([\\s\\S]*?)\\r?\\n?\\1[`~]*[ \\t]*$",
    RegexOption.IGNORE_CASE,
)

private val OpenGenuiFence = Regex(
    "^(`{3,}|~{3,})[ \\t]*genui[ \\t]*\\r?\\n([\\s\\S]*)$",
    RegexOption.IGNORE_CASE,
)

/**
 * Extracts the source body of a top-level ```genui (or ~~~genui) fence. When [allowUnclosed] is
 * true (streaming tail), an unclosed opening fence returns `GenuiFence(source, closed = false)`
 * so the surface compiles and updates progressively while streaming.
 */
internal fun genuiFenceSource(block: String, allowUnclosed: Boolean = false): GenuiFence? {
    val trimmed = block.trim()
    ClosedGenuiFence.matchEntire(trimmed)?.let { match ->
        val body = match.groupValues[2]
        if (body.isBlank() || body.toByteArray(Charsets.UTF_8).size > GenuiCatalog.MAX_SOURCE_BYTES) return null
        return GenuiFence(source = body, closed = true)
    }
    if (!allowUnclosed) return null
    OpenGenuiFence.matchEntire(trimmed)?.let { match ->
        val body = match.groupValues[2]
        if (body.isBlank() || body.toByteArray(Charsets.UTF_8).size > GenuiCatalog.MAX_SOURCE_BYTES) return null
        return GenuiFence(source = body, closed = false)
    }
    return null
}

// Prop lookup helpers matching catalog defaults.

internal fun Map<String, GenuiValue>.genuiString(key: String, default: String = ""): String = when (val value = this[key]) {
    is GenuiValue.Text -> value.value
    is GenuiValue.Number -> GenuiNumberFormat.format(value.value)
    else -> default
}

internal fun Map<String, GenuiValue>.genuiOptionalString(key: String): String? =
    (this[key] as? GenuiValue.Text)?.value

internal fun Map<String, GenuiValue>.genuiNumber(key: String, default: Double = 0.0): Double {
    val value = (this[key] as? GenuiValue.Number)?.value ?: return default
    return if (value.isFinite()) value else default
}

internal fun Map<String, GenuiValue>.genuiOptionalNumber(key: String): Double? {
    val value = (this[key] as? GenuiValue.Number)?.value ?: return null
    return value.takeIf { it.isFinite() }
}

internal fun Map<String, GenuiValue>.genuiBool(key: String, default: Boolean = false): Boolean = when (val value = this[key]) {
    is GenuiValue.Bool -> value.value
    is GenuiValue.Number -> value.value != 0.0 && !value.value.isNaN()
    is GenuiValue.Text -> value.value.isNotEmpty()
    GenuiValue.Null, GenuiValue.Undefined -> false
    null -> default
    else -> true
}

internal fun Map<String, GenuiValue>.genuiFunction(key: String): GenuiValue.FunctionRef? =
    this[key] as? GenuiValue.FunctionRef

internal fun Map<String, GenuiValue>.genuiArray(key: String): List<GenuiValue>? =
    (this[key] as? GenuiValue.Array)?.items

internal fun Map<String, GenuiValue>.genuiObj(key: String): Map<String, GenuiValue>? =
    (this[key] as? GenuiValue.Obj)?.fields
