package app.lody.android.chat.genui

import android.graphics.Canvas as NativeCanvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint as NativePaint
import android.graphics.Path as NativePath
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.lody.android.designsystem.LodyTheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Confined SVG renderer behind [GenuiCatalog.svgAllowedAttributes]. Unlisted attributes (`href`,
 * `style`, event handlers, `foreignObject`, animations) are never read. Draws directly onto a
 * Compose [Canvas] in `viewBox` coordinates so interactive 3D/chart SVGs re-render smoothly on
 * every slider drag with zero XML parsing overhead.
 */
@Composable
internal fun GenuiSvgView(
    node: GenuiRenderedNode.Element,
    onInvoke: GenuiInvokeHandler = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val labelInk = LodyTheme.colors.textPrimary
    val spec = remember(node) { parseSvgSpec(node) }
    val hitRegions = remember(node) { collectSvgHitRegions(node) }
    val onPointerDown = node.props.genuiFunction("onPointerDown")
    val onPointerMove = node.props.genuiFunction("onPointerMove")
    val onPointerUp = node.props.genuiFunction("onPointerUp")
    val hasPointerHandlers = onPointerDown != null || onPointerMove != null || onPointerUp != null
    val hasInteraction = hasPointerHandlers || hitRegions.isNotEmpty()
    val latestInvoke by rememberUpdatedState(onInvoke)
    val latestPointerDown by rememberUpdatedState(onPointerDown)
    val latestPointerMove by rememberUpdatedState(onPointerMove)
    val latestPointerUp by rememberUpdatedState(onPointerUp)
    val latestHitRegions by rememberUpdatedState(hitRegions)

    val projection = remember(spec) {
        SvgViewportProjection(
            viewBoxX = spec.viewBoxX,
            viewBoxY = spec.viewBoxY,
            viewBoxWidth = spec.viewBoxWidth,
            viewBoxHeight = spec.viewBoxHeight,
            preserveAspectRatioNone = spec.preserveAspectRatioNone,
            leftAligned = spec.explicitWidth != null,
        )
    }
    val ratio = (spec.aspectWidth / spec.aspectHeight).coerceIn(0.05f, 20f)
    val a11yModifier = if (!spec.ariaLabel.isNullOrBlank()) {
        Modifier.semantics {
            contentDescription = spec.ariaLabel
            role = Role.Image
        }
    } else {
        Modifier
    }
    val sizeModifier = if (spec.explicitWidth != null) {
        Modifier.width(spec.explicitWidth.dp).aspectRatio(ratio)
    } else {
        Modifier.fillMaxWidth().aspectRatio(ratio)
    }
    val pointerModifier = if (hasInteraction) {
        Modifier.pointerInput(projection, hasPointerHandlers) {
            val touchSlop = viewConfiguration.touchSlop
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val w = size.width.toFloat()
                val h = size.height.toFloat()
                val startPos = down.position
                var lastPos = startPos
                var dragged = false
                val downProjected = projection.project(startPos.x, startPos.y, w, h)
                if (downProjected != null && latestPointerDown != null) {
                    down.consume()
                    latestPointerDown?.let { ref ->
                        latestInvoke(ref, listOf(svgPointerEventArg(downProjected.first, downProjected.second, pressed = true)))
                    }
                }
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: event.changes.firstOrNull() ?: break
                    lastPos = change.position
                    val moved = hypot((lastPos.x - startPos.x).toDouble(), (lastPos.y - startPos.y).toDouble())
                    if (moved > touchSlop) dragged = true
                    if (!change.pressed) {
                        val upProjected = projection.project(lastPos.x, lastPos.y, w, h)
                        if (upProjected != null) {
                            latestPointerUp?.let { ref ->
                                change.consume()
                                latestInvoke(ref, listOf(svgPointerEventArg(upProjected.first, upProjected.second, pressed = false)))
                            }
                            if (!dragged && latestHitRegions.isNotEmpty()) {
                                val hit = hitTestSvgRegions(latestHitRegions, upProjected.first, upProjected.second)
                                if (hit != null) {
                                    change.consume()
                                    latestInvoke(hit, emptyList())
                                }
                            }
                        }
                        break
                    }
                    if (change.positionChanged() && latestPointerMove != null) {
                        change.consume()
                        val moveProjected = projection.project(lastPos.x, lastPos.y, w, h)
                        if (moveProjected != null) {
                            latestPointerMove?.let { ref ->
                                latestInvoke(ref, listOf(svgPointerEventArg(moveProjected.first, moveProjected.second, pressed = true)))
                            }
                        }
                    } else if (hasPointerHandlers && dragged) {
                        change.consume()
                    }
                }
            }
        }
    } else {
        Modifier
    }

    Canvas(
        modifier = modifier
            .then(sizeModifier)
            .clipToBounds()
            .then(pointerModifier)
            .then(a11yModifier),
    ) {
        if (size.width <= 0f || size.height <= 0f || spec.viewBoxWidth <= 0f || spec.viewBoxHeight <= 0f) return@Canvas
        val scaleX = if (spec.preserveAspectRatioNone) {
            size.width / spec.viewBoxWidth
        } else {
            min(size.width / spec.viewBoxWidth, size.height / spec.viewBoxHeight)
        }
        val scaleY = if (spec.preserveAspectRatioNone) {
            size.height / spec.viewBoxHeight
        } else {
            scaleX
        }
        val offsetX = when {
            spec.preserveAspectRatioNone -> 0f
            spec.explicitWidth != null -> 0f
            else -> (size.width - spec.viewBoxWidth * scaleX) / 2f
        }
        val offsetY = if (spec.preserveAspectRatioNone) 0f else (size.height - spec.viewBoxHeight * scaleY) / 2f
        val currentColorArgb = labelInk.toArgb()

        drawIntoCanvas { composeCanvas ->
            val canvas = composeCanvas.nativeCanvas
            val saved = canvas.save()
            try {
                canvas.translate(offsetX, offsetY)
                canvas.scale(scaleX, scaleY)
                canvas.translate(-spec.viewBoxX, -spec.viewBoxY)
                val rootPaint = resolveSvgPaint(spec.rootProps, SvgPaint())
                val defs = collectSvgDefs(node)
                for (child in node.children) {
                    drawSvgNode(child, rootPaint, currentColorArgb, canvas, defs)
                }
            } finally {
                canvas.restoreToCount(saved)
            }
        }
    }
}

private data class SvgSpec(
    val viewBoxX: Float,
    val viewBoxY: Float,
    val viewBoxWidth: Float,
    val viewBoxHeight: Float,
    val explicitWidth: Float?,
    val explicitHeight: Float?,
    val aspectWidth: Float,
    val aspectHeight: Float,
    val preserveAspectRatioNone: Boolean,
    val ariaLabel: String?,
    val rootProps: Map<String, GenuiValue>,
)

private fun filterAllowedProps(tag: String, raw: Map<String, GenuiValue>): Map<String, GenuiValue> {
    val allowed = GenuiCatalog.svgAllowedAttributes(tag)
    if (allowed.isEmpty()) return emptyMap()
    val filtered = LinkedHashMap<String, GenuiValue>(raw.size)
    for ((k, v) in raw) {
        if (k in allowed) filtered[k] = v
    }
    return filtered
}

private fun parseSvgSpec(node: GenuiRenderedNode.Element): SvgSpec {
    val props = filterAllowedProps("svg", node.props)
    val explicitWidth = svgExplicitLength(props, "width")
    val explicitHeight = svgExplicitLength(props, "height")
    val rawViewBox = svgAttr(props, "viewBox") ?: svgAttr(props, "view-box")
    val box = rawViewBox?.let(::parseViewBox)
    val vx: Float
    val vy: Float
    val vw: Float
    val vh: Float
    if (box != null && box.width() > 0f && box.height() > 0f) {
        vx = box.left
        vy = box.top
        vw = box.width()
        vh = box.height()
    } else {
        vx = 0f
        vy = 0f
        vw = max(1f, explicitWidth ?: 300f)
        vh = max(1f, explicitHeight ?: 150f)
    }
    val aspectW = if (explicitWidth != null && explicitHeight != null) explicitWidth else vw
    val aspectH = if (explicitWidth != null && explicitHeight != null) explicitHeight else vh
    val par = (svgAttr(props, "preserveAspectRatio") ?: svgAttr(props, "preserve-aspect-ratio"))?.trim()
    return SvgSpec(
        viewBoxX = vx,
        viewBoxY = vy,
        viewBoxWidth = vw,
        viewBoxHeight = vh,
        explicitWidth = explicitWidth,
        explicitHeight = explicitHeight,
        aspectWidth = max(1f, aspectW),
        aspectHeight = max(1f, aspectH),
        preserveAspectRatioNone = par.equals("none", ignoreCase = true),
        ariaLabel = svgAttr(props, "aria-label"),
        rootProps = props,
    )
}

private sealed interface SvgPaintColor {
    data object Current : SvgPaintColor
    data object None : SvgPaintColor
    data class Fixed(val argb: Int) : SvgPaintColor
    data class Ref(val id: String) : SvgPaintColor
}

private data class SvgGradientStop(val offset: Float, val colorArgb: Int)

private sealed interface SvgGradientDef {
    val stops: List<SvgGradientStop>
    val userSpace: Boolean

    data class Linear(
        val x1: Float,
        val y1: Float,
        val x2: Float,
        val y2: Float,
        override val stops: List<SvgGradientStop>,
        override val userSpace: Boolean,
    ) : SvgGradientDef

    data class Radial(
        val cx: Float,
        val cy: Float,
        val r: Float,
        override val stops: List<SvgGradientStop>,
        override val userSpace: Boolean,
    ) : SvgGradientDef
}

private data class SvgDefs(
    val gradients: Map<String, SvgGradientDef> = emptyMap(),
)

private val SafeSvgUrlRef = Regex("^url\\(#([A-Za-z_][\\w-]{0,63})\\)$")

private fun parseFractionOrNumber(raw: String?, default: Float): Float {
    val trimmed = raw?.trim() ?: return default
    if (trimmed.endsWith('%')) {
        val n = parseLeadingNumber(trimmed.dropLast(1)) ?: return default
        return (n / 100.0).toFloat()
    }
    val n = parseLeadingNumber(trimmed) ?: return default
    return n.toFloat()
}

private fun collectSvgDefs(root: GenuiRenderedNode.Element): SvgDefs {
    val gradients = LinkedHashMap<String, SvgGradientDef>()
    fun walk(node: GenuiRenderedNode) {
        if (node !is GenuiRenderedNode.Element) return
        when (node.tag) {
            "linearGradient", "radialGradient" -> {
                val props = filterAllowedProps(node.tag, node.props)
                val id = svgAttr(props, "id")?.trim().orEmpty()
                if (id.isNotEmpty()) {
                    val stops = node.children.mapNotNull { child ->
                        if (child !is GenuiRenderedNode.Element || child.tag != "stop") return@mapNotNull null
                        val sp = filterAllowedProps("stop", child.props)
                        val offset = parseFractionOrNumber(svgAttr(sp, "offset"), 0f).coerceIn(0f, 1f)
                        val rawColor = svgAttr(sp, "stop-color") ?: "#000000"
                        val baseArgb = parseSvgColorArgb(rawColor) ?: 0xFF000000.toInt()
                        val stopOpacity = clampUnit(svgNumber(sp, "stop-opacity", 1f))
                        val alpha = (((baseArgb ushr 24) and 0xFF) * stopOpacity).toInt().coerceIn(0, 255)
                        SvgGradientStop(offset, (alpha shl 24) or (baseArgb and 0x00FF_FFFF))
                    }.sortedBy { it.offset }
                    if (stops.isNotEmpty()) {
                        val userSpace = svgAttr(props, "gradientUnits") == "userSpaceOnUse"
                        if (node.tag == "linearGradient") {
                            gradients[id] = SvgGradientDef.Linear(
                                x1 = parseFractionOrNumber(svgAttr(props, "x1"), 0f),
                                y1 = parseFractionOrNumber(svgAttr(props, "y1"), 0f),
                                x2 = parseFractionOrNumber(svgAttr(props, "x2"), 1f),
                                y2 = parseFractionOrNumber(svgAttr(props, "y2"), 0f),
                                stops = stops,
                                userSpace = userSpace,
                            )
                        } else {
                            gradients[id] = SvgGradientDef.Radial(
                                cx = parseFractionOrNumber(svgAttr(props, "cx"), 0.5f),
                                cy = parseFractionOrNumber(svgAttr(props, "cy"), 0.5f),
                                r = max(0.001f, parseFractionOrNumber(svgAttr(props, "r"), 0.5f)),
                                stops = stops,
                                userSpace = userSpace,
                            )
                        }
                    }
                }
            }
            "defs", "svg", "g" -> {
                for (child in node.children) walk(child)
            }
        }
    }
    walk(root)
    return SvgDefs(gradients = gradients)
}

private data class SvgPaint(
    val color: SvgPaintColor = SvgPaintColor.Current,
    val fill: SvgPaintColor = SvgPaintColor.Current,
    val fillOpacity: Float = 1f,
    val fillEvenOdd: Boolean = false,
    val stroke: SvgPaintColor? = null,
    val strokeWidth: Float = 1f,
    val strokeOpacity: Float = 1f,
    val dash: FloatArray? = null,
    val dashOffset: Float = 0f,
    val lineCap: NativePaint.Cap = NativePaint.Cap.BUTT,
    val lineJoin: NativePaint.Join = NativePaint.Join.MITER,
    val miterLimit: Float = 4f,
    val opacity: Float = 1f,
)

private fun svgAttr(props: Map<String, GenuiValue>, name: String): String? = when (val v = props[name]) {
    is GenuiValue.Text -> v.value
    is GenuiValue.Number -> GenuiNumberFormat.format(v.value)
    is GenuiValue.Bool -> if (v.value) "true" else "false"
    else -> null
}

private fun svgNumber(props: Map<String, GenuiValue>, name: String, default: Float = 0f): Float {
    val raw = svgAttr(props, name)?.trim() ?: return default
    val parsed = parseLeadingNumber(raw) ?: return default
    return if (parsed.isFinite()) parsed.toFloat() else default
}

private fun svgExplicitLength(props: Map<String, GenuiValue>, name: String): Float? {
    val raw = svgAttr(props, name)?.trim() ?: return null
    if (raw.isEmpty() || raw.endsWith('%')) return null
    val parsed = parseLeadingNumber(raw) ?: return null
    if (!parsed.isFinite() || parsed <= 0.0) return null
    return min(parsed, 4096.0).toFloat()
}

internal fun parseLeadingNumber(raw: String): Double? {
    val sb = StringBuilder()
    var seenDot = false
    var i = 0
    while (i < raw.length) {
        val ch = raw[i]
        when {
            ch == '+' || ch == '-' -> {
                if (sb.isEmpty()) {
                    sb.append(ch)
                    i++
                } else {
                    break
                }
            }
            ch.isDigit() -> {
                sb.append(ch)
                i++
            }
            ch == '.' && !seenDot -> {
                seenDot = true
                sb.append(ch)
                i++
            }
            ch == 'e' || ch == 'E' -> {
                sb.append(ch)
                i++
                if (i < raw.length && (raw[i] == '+' || raw[i] == '-')) {
                    sb.append(raw[i])
                    i++
                }
            }
            else -> break
        }
    }
    return sb.toString().toDoubleOrNull()
}

private fun parseViewBox(raw: String): RectF? {
    val nums = raw.split(Regex("[\\s,]+")).mapNotNull { it.toDoubleOrNull() }
    if (nums.size != 4) return null
    val x = nums[0].toFloat()
    val y = nums[1].toFloat()
    val w = nums[2].toFloat()
    val h = nums[3].toFloat()
    if (!x.isFinite() || !y.isFinite() || !w.isFinite() || !h.isFinite()) return null
    return RectF(x, y, x + w, y + h)
}

internal fun parseSvgColorArgb(raw: String): Int? = when (val parsed = parseSvgColor(raw)) {
    is SvgPaintColor.Fixed -> parsed.argb
    else -> null
}

private fun parseSvgColor(raw: String): SvgPaintColor {
    val trimmed = raw.trim()
    SafeSvgUrlRef.matchEntire(trimmed)?.let { match ->
        return SvgPaintColor.Ref(match.groupValues[1])
    }
    val value = trimmed.lowercase()
    if (value == "none" || value == "transparent") return SvgPaintColor.None
    if (value.isEmpty() || value == "currentcolor") return SvgPaintColor.Current
    NamedSvgColors[value]?.let { return SvgPaintColor.Fixed(it) }
    if (value.startsWith('#')) {
        val hex = value.substring(1)
        val parsed = hex.toLongOrNull(16) ?: return SvgPaintColor.Current
        return when (hex.length) {
            3 -> {
                val r = (((parsed shr 8) and 0xF) * 17).toInt()
                val g = (((parsed shr 4) and 0xF) * 17).toInt()
                val b = ((parsed and 0xF) * 17).toInt()
                SvgPaintColor.Fixed(argb(255, r, g, b))
            }
            4 -> {
                val r = (((parsed shr 12) and 0xF) * 17).toInt()
                val g = (((parsed shr 8) and 0xF) * 17).toInt()
                val b = (((parsed shr 4) and 0xF) * 17).toInt()
                val a = ((parsed and 0xF) * 17).toInt()
                SvgPaintColor.Fixed(argb(a, r, g, b))
            }
            6 -> {
                val r = ((parsed shr 16) and 0xFF).toInt()
                val g = ((parsed shr 8) and 0xFF).toInt()
                val b = (parsed and 0xFF).toInt()
                SvgPaintColor.Fixed(argb(255, r, g, b))
            }
            8 -> {
                val r = ((parsed shr 24) and 0xFF).toInt()
                val g = ((parsed shr 16) and 0xFF).toInt()
                val b = ((parsed shr 8) and 0xFF).toInt()
                val a = (parsed and 0xFF).toInt()
                SvgPaintColor.Fixed(argb(a, r, g, b))
            }
            else -> SvgPaintColor.Current
        }
    }
    if (value.startsWith("rgb")) {
        val body = value.removePrefix("rgba(").removePrefix("rgb(").removeSuffix(")").replace('/', ' ')
        val nums = body.split(Regex("[\\s,]+")).mapNotNull(::parseLeadingNumber)
        if (nums.size >= 3) {
            val r = nums[0].coerceIn(0.0, 255.0).toInt()
            val g = nums[1].coerceIn(0.0, 255.0).toInt()
            val b = nums[2].coerceIn(0.0, 255.0).toInt()
            val a = if (nums.size > 3) (nums[3].coerceIn(0.0, 1.0) * 255.0).toInt() else 255
            return SvgPaintColor.Fixed(argb(a, r, g, b))
        }
    }
    if (value.startsWith("hsl")) {
        val body = value.removePrefix("hsla(").removePrefix("hsl(").removeSuffix(")").replace('/', ' ')
        val nums = body.split(Regex("[\\s,]+")).mapNotNull(::parseLeadingNumber)
        if (nums.size >= 3) {
            val h = (((nums[0] % 360.0) + 360.0) % 360.0) / 360.0
            val s = (nums[1] / 100.0).coerceIn(0.0, 1.0)
            val l = (nums[2] / 100.0).coerceIn(0.0, 1.0)
            val a = if (nums.size > 3) nums[3].coerceIn(0.0, 1.0) else 1.0
            val c = (1.0 - abs(2.0 * l - 1.0)) * s
            val x = c * (1.0 - abs((h * 6.0) % 2.0 - 1.0))
            val m = l - c / 2.0
            val (r1, g1, b1) = when {
                h * 6.0 < 1.0 -> Triple(c, x, 0.0)
                h * 6.0 < 2.0 -> Triple(x, c, 0.0)
                h * 6.0 < 3.0 -> Triple(0.0, c, x)
                h * 6.0 < 4.0 -> Triple(0.0, x, c)
                h * 6.0 < 5.0 -> Triple(x, 0.0, c)
                else -> Triple(c, 0.0, x)
            }
            return SvgPaintColor.Fixed(
                argb(
                    (a * 255.0).toInt().coerceIn(0, 255),
                    ((r1 + m) * 255.0).toInt().coerceIn(0, 255),
                    ((g1 + m) * 255.0).toInt().coerceIn(0, 255),
                    ((b1 + m) * 255.0).toInt().coerceIn(0, 255),
                ),
            )
        }
    }
    return SvgPaintColor.Current
}

private fun argb(a: Int, r: Int, g: Int, b: Int): Int =
    ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

private val NamedSvgColors: Map<String, Int> = mapOf(
    "black" to 0xFF000000.toInt(),
    "white" to 0xFFFFFFFF.toInt(),
    "red" to 0xFFE53935.toInt(),
    "green" to 0xFF43A047.toInt(),
    "blue" to 0xFF1E88E5.toInt(),
    "orange" to 0xFFFB8C00.toInt(),
    "yellow" to 0xFFFDD835.toInt(),
    "purple" to 0xFF8E24AA.toInt(),
    "cyan" to 0xFF00ACC1.toInt(),
    "teal" to 0xFF00897B.toInt(),
    "pink" to 0xFFD81B60.toInt(),
    "gray" to 0xFF757575.toInt(),
    "grey" to 0xFF757575.toInt(),
    "slate" to 0xFF64748B.toInt(),
)

private fun clampUnit(value: Float): Float = if (value.isFinite()) value.coerceIn(0f, 1f) else 1f

private fun resolveSvgPaint(props: Map<String, GenuiValue>, inherited: SvgPaint): SvgPaint {
    var color = inherited.color
    svgAttr(props, "color")?.let { color = parseSvgColor(it) }
    var fill = inherited.fill
    svgAttr(props, "fill")?.let { fill = parseSvgColor(it) }
    var stroke = inherited.stroke
    svgAttr(props, "stroke")?.let { stroke = parseSvgColor(it) }
    val fillOpacity = if ("fill-opacity" in props) clampUnit(svgNumber(props, "fill-opacity", 1f)) else inherited.fillOpacity
    val fillEvenOdd = when (svgAttr(props, "fill-rule")?.lowercase()) {
        "evenodd" -> true
        "nonzero" -> false
        else -> inherited.fillEvenOdd
    }
    val strokeOpacity = if ("stroke-opacity" in props) clampUnit(svgNumber(props, "stroke-opacity", 1f)) else inherited.strokeOpacity
    val strokeWidth = if ("stroke-width" in props) max(0f, svgNumber(props, "stroke-width", 1f)) else inherited.strokeWidth
    val dashOffset = if ("stroke-dashoffset" in props) svgNumber(props, "stroke-dashoffset", 0f) else inherited.dashOffset
    val miterLimit = if ("stroke-miterlimit" in props) max(1f, svgNumber(props, "stroke-miterlimit", 4f)) else inherited.miterLimit
    val dash = if ("stroke-dasharray" in props) {
        val raw = svgAttr(props, "stroke-dasharray")?.trim().orEmpty()
        if (raw.isEmpty() || raw.equals("none", ignoreCase = true)) {
            null
        } else {
            val values = raw.split(Regex("[\\s,]+")).mapNotNull(::parseLeadingNumber).map { max(0f, it.toFloat()) }
            when {
                values.isEmpty() -> null
                values.size == 1 -> floatArrayOf(values[0], values[0])
                values.size % 2 == 1 -> FloatArray(values.size * 2) { values[it % values.size] }
                else -> values.toFloatArray()
            }
        }
    } else {
        inherited.dash
    }
    val lineCap = when (svgAttr(props, "stroke-linecap")?.lowercase()) {
        "round" -> NativePaint.Cap.ROUND
        "square" -> NativePaint.Cap.SQUARE
        "butt" -> NativePaint.Cap.BUTT
        else -> inherited.lineCap
    }
    val lineJoin = when (svgAttr(props, "stroke-linejoin")?.lowercase()) {
        "round" -> NativePaint.Join.ROUND
        "bevel" -> NativePaint.Join.BEVEL
        "miter" -> NativePaint.Join.MITER
        else -> inherited.lineJoin
    }
    val nodeOpacity = if ("opacity" in props) clampUnit(svgNumber(props, "opacity", 1f)) else 1f
    return SvgPaint(
        color = color,
        fill = fill,
        fillOpacity = fillOpacity,
        fillEvenOdd = fillEvenOdd,
        stroke = stroke,
        strokeWidth = strokeWidth,
        strokeOpacity = strokeOpacity,
        dash = dash,
        dashOffset = dashOffset,
        lineCap = lineCap,
        lineJoin = lineJoin,
        miterLimit = miterLimit,
        opacity = inherited.opacity * nodeOpacity,
    )
}

private fun resolveColorArgb(color: SvgPaintColor, paint: SvgPaint, currentColorArgb: Int, opacity: Float): Int? {
    val base = when (color) {
        SvgPaintColor.None -> return null
        SvgPaintColor.Current -> when (val inheritedColor = paint.color) {
            is SvgPaintColor.Fixed -> inheritedColor.argb
            else -> currentColorArgb
        }
        is SvgPaintColor.Fixed -> color.argb
        is SvgPaintColor.Ref -> return null
    }
    val baseAlpha = (base ushr 24) and 0xFF
    val alpha = (baseAlpha * clampUnit(opacity)).toInt().coerceIn(0, 255)
    return (alpha shl 24) or (base and 0x00FF_FFFF)
}

private fun buildGradientShader(
    refId: String,
    defs: SvgDefs,
    bounds: RectF,
    opacity: Float,
): Shader? {
    val grad = defs.gradients[refId] ?: return null
    val stops = grad.stops
    val colors = IntArray(stops.size) { i ->
        val c = stops[i].colorArgb
        val a = (((c ushr 24) and 0xFF) * clampUnit(opacity)).toInt().coerceIn(0, 255)
        (a shl 24) or (c and 0x00FF_FFFF)
    }
    val positions = FloatArray(stops.size) { stops[it].offset }
    val w = max(1f, bounds.width())
    val h = max(1f, bounds.height())
    return when (grad) {
        is SvgGradientDef.Linear -> {
            val x1 = if (grad.userSpace) grad.x1 else bounds.left + grad.x1 * w
            val y1 = if (grad.userSpace) grad.y1 else bounds.top + grad.y1 * h
            val x2 = if (grad.userSpace) grad.x2 else bounds.left + grad.x2 * w
            val y2 = if (grad.userSpace) grad.y2 else bounds.top + grad.y2 * h
            LinearGradient(x1, y1, x2, y2, colors, positions, Shader.TileMode.CLAMP)
        }
        is SvgGradientDef.Radial -> {
            val cx = if (grad.userSpace) grad.cx else bounds.left + grad.cx * w
            val cy = if (grad.userSpace) grad.cy else bounds.top + grad.cy * h
            val r = max(0.5f, if (grad.userSpace) grad.r else grad.r * max(w, h))
            RadialGradient(cx, cy, r, colors, positions, Shader.TileMode.CLAMP)
        }
    }
}

private fun drawSvgNode(
    node: GenuiRenderedNode,
    inherited: SvgPaint,
    currentColorArgb: Int,
    canvas: NativeCanvas,
    defs: SvgDefs = SvgDefs(),
) {
    if (node !is GenuiRenderedNode.Element) return
    if (node.tag == "defs" || node.tag == "linearGradient" || node.tag == "radialGradient" ||
        node.tag == "stop" || node.tag == "clipPath" || node.tag == "marker"
    ) {
        return
    }
    val props = filterAllowedProps(node.tag, node.props)
    val paint = resolveSvgPaint(props, inherited)
    val matrix = svgAttr(props, "transform")?.let(::parseSvgTransform)
    val saved = if (matrix != null) {
        canvas.save().also { canvas.concat(matrix) }
    } else {
        -1
    }
    try {
        when (node.tag) {
            "g" -> {
                for (child in node.children) {
                    drawSvgNode(child, paint, currentColorArgb, canvas, defs)
                }
            }
            "rect" -> {
                val x = svgNumber(props, "x")
                val y = svgNumber(props, "y")
                val w = svgNumber(props, "width")
                val h = svgNumber(props, "height")
                if (w <= 0f || h <= 0f) return
                val rx = min(max(0f, svgNumber(props, "rx")), w / 2f)
                val ry = if ("ry" in props) min(max(0f, svgNumber(props, "ry")), h / 2f) else rx
                val path = NativePath().apply {
                    if (rx > 0f || ry > 0f) {
                        addRoundRect(RectF(x, y, x + w, y + h), rx, ry, NativePath.Direction.CW)
                    } else {
                        addRect(x, y, x + w, y + h, NativePath.Direction.CW)
                    }
                }
                paintSvgPath(path, paint, currentColorArgb, canvas, defs)
            }
            "circle" -> {
                val r = svgNumber(props, "r")
                if (r <= 0f) return
                val cx = svgNumber(props, "cx")
                val cy = svgNumber(props, "cy")
                val path = NativePath().apply { addCircle(cx, cy, r, NativePath.Direction.CW) }
                paintSvgPath(path, paint, currentColorArgb, canvas, defs)
            }
            "ellipse" -> {
                val rx = svgNumber(props, "rx")
                val ry = svgNumber(props, "ry")
                if (rx <= 0f || ry <= 0f) return
                val cx = svgNumber(props, "cx")
                val cy = svgNumber(props, "cy")
                val path = NativePath().apply {
                    addOval(RectF(cx - rx, cy - ry, cx + rx, cy + ry), NativePath.Direction.CW)
                }
                paintSvgPath(path, paint, currentColorArgb, canvas, defs)
            }
            "line" -> {
                val path = NativePath().apply {
                    moveTo(svgNumber(props, "x1"), svgNumber(props, "y1"))
                    lineTo(svgNumber(props, "x2"), svgNumber(props, "y2"))
                }
                val strokePaint = paint.copy(
                    fill = SvgPaintColor.None,
                    stroke = paint.stroke ?: SvgPaintColor.Current,
                )
                paintSvgPath(path, strokePaint, currentColorArgb, canvas, defs)
            }
            "polyline", "polygon" -> {
                val pts = parseSvgPoints(svgAttr(props, "points").orEmpty())
                if (pts.size < 4) return
                val path = NativePath().apply {
                    moveTo(pts[0], pts[1])
                    var i = 2
                    while (i + 1 < pts.size) {
                        lineTo(pts[i], pts[i + 1])
                        i += 2
                    }
                    if (node.tag == "polygon") close()
                }
                val finalPaint = if (node.tag == "polyline") {
                    paint.copy(
                        fill = if ("fill" in props) paint.fill else SvgPaintColor.None,
                        stroke = paint.stroke ?: SvgPaintColor.Current,
                    )
                } else {
                    paint
                }
                paintSvgPath(path, finalPaint, currentColorArgb, canvas, defs)
            }
            "path" -> {
                val rawD = svgAttr(props, "d") ?: return
                val path = parseSvgPath(rawD) ?: return
                paintSvgPath(path, paint, currentColorArgb, canvas, defs)
            }
            "svg:text", "svg:tspan" -> {
                drawSvgText(node.children, props, paint, currentColorArgb, canvas)
            }
        }
    } finally {
        if (saved >= 0) canvas.restoreToCount(saved)
    }
}

private fun paintSvgPath(
    path: NativePath,
    paint: SvgPaint,
    currentColorArgb: Int,
    canvas: NativeCanvas,
    defs: SvgDefs = SvgDefs(),
) {
    val fillRef = paint.fill as? SvgPaintColor.Ref
    val strokeRef = paint.stroke as? SvgPaintColor.Ref
    val fillArgb = resolveColorArgb(paint.fill, paint, currentColorArgb, paint.opacity * paint.fillOpacity)
    val strokeArgb = paint.stroke?.let {
        if (paint.strokeWidth > 0f) resolveColorArgb(it, paint, currentColorArgb, paint.opacity * paint.strokeOpacity) else null
    }
    if (fillArgb == null && fillRef == null && strokeArgb == null && strokeRef == null) return
    path.fillType = if (paint.fillEvenOdd) NativePath.FillType.EVEN_ODD else NativePath.FillType.WINDING
    val bounds = if (fillRef != null || strokeRef != null) {
        RectF().also { path.computeBounds(it, true) }
    } else {
        null
    }

    if (fillRef != null && bounds != null) {
        val shader = buildGradientShader(fillRef.id, defs, bounds, paint.opacity * paint.fillOpacity)
        if (shader != null) {
            val fillPaint = NativePaint(NativePaint.ANTI_ALIAS_FLAG).apply {
                style = NativePaint.Style.FILL
                this.shader = shader
            }
            canvas.drawPath(path, fillPaint)
        }
    } else if (fillArgb != null && ((fillArgb ushr 24) and 0xFF) > 0) {
        val fillPaint = NativePaint(NativePaint.ANTI_ALIAS_FLAG).apply {
            style = NativePaint.Style.FILL
            color = fillArgb
        }
        canvas.drawPath(path, fillPaint)
    }
    if (paint.strokeWidth > 0f && strokeRef != null && bounds != null) {
        val shader = buildGradientShader(strokeRef.id, defs, bounds, paint.opacity * paint.strokeOpacity)
        if (shader != null) {
            val strokePaint = NativePaint(NativePaint.ANTI_ALIAS_FLAG).apply {
                style = NativePaint.Style.STROKE
                this.shader = shader
                strokeWidth = paint.strokeWidth
                strokeCap = paint.lineCap
                strokeJoin = paint.lineJoin
                strokeMiter = paint.miterLimit
                paint.dash?.takeIf { it.size >= 2 && it.any { seg -> seg > 0f } }?.let { intervals ->
                    pathEffect = DashPathEffect(intervals, paint.dashOffset)
                }
            }
            canvas.drawPath(path, strokePaint)
        }
    } else if (strokeArgb != null && ((strokeArgb ushr 24) and 0xFF) > 0) {
        val strokePaint = NativePaint(NativePaint.ANTI_ALIAS_FLAG).apply {
            style = NativePaint.Style.STROKE
            color = strokeArgb
            strokeWidth = paint.strokeWidth
            strokeCap = paint.lineCap
            strokeJoin = paint.lineJoin
            strokeMiter = paint.miterLimit
            paint.dash?.takeIf { it.size >= 2 && it.any { seg -> seg > 0f } }?.let { intervals ->
                pathEffect = DashPathEffect(intervals, paint.dashOffset)
            }
        }
        canvas.drawPath(path, strokePaint)
    }
}

private fun drawSvgText(
    children: List<GenuiRenderedNode>,
    props: Map<String, GenuiValue>,
    paint: SvgPaint,
    currentColorArgb: Int,
    canvas: NativeCanvas,
) {
    val baseX = svgNumber(props, "x") + svgNumber(props, "dx")
    val baseY = svgNumber(props, "y") + svgNumber(props, "dy")
    val baseAnchor = (svgAttr(props, "text-anchor") ?: "start").lowercase()
    val hasTspans = children.any { it is GenuiRenderedNode.Element && it.tag == "svg:tspan" }
    if (!hasTspans) {
        val text = children.joinToString(separator = "") { it.plainText }
        drawSvgTextRun(text, baseX, baseY, baseAnchor, props, paint, currentColorArgb, canvas)
        return
    }
    var cursorX = baseX
    var cursorY = baseY
    for (child in children) {
        if (child is GenuiRenderedNode.Element && child.tag == "svg:tspan") {
            val spanProps = filterAllowedProps("svg:tspan", child.props)
            val merged = LinkedHashMap<String, GenuiValue>(props.size + spanProps.size).apply {
                putAll(props)
                putAll(spanProps)
            }
            val spanPaint = resolveSvgPaint(spanProps, paint)
            val x = if ("x" in spanProps) {
                svgNumber(spanProps, "x") + svgNumber(spanProps, "dx")
            } else {
                cursorX + svgNumber(spanProps, "dx")
            }
            val y = if ("y" in spanProps) {
                svgNumber(spanProps, "y") + svgNumber(spanProps, "dy")
            } else {
                cursorY + svgNumber(spanProps, "dy")
            }
            val anchor = (svgAttr(spanProps, "text-anchor") ?: baseAnchor).lowercase()
            val text = child.children.joinToString(separator = "") { it.plainText }
            val advance = drawSvgTextRun(text, x, y, anchor, merged, spanPaint, currentColorArgb, canvas)
            cursorX = x + advance
            cursorY = y
        } else {
            val text = child.plainText
            val advance = drawSvgTextRun(text, cursorX, cursorY, baseAnchor, props, paint, currentColorArgb, canvas)
            cursorX += advance
        }
    }
}

private fun drawSvgTextRun(
    text: String,
    x: Float,
    y: Float,
    anchor: String,
    props: Map<String, GenuiValue>,
    paint: SvgPaint,
    currentColorArgb: Int,
    canvas: NativeCanvas,
): Float {
    if (text.isEmpty()) return 0f
    val fontSize = svgNumber(props, "font-size", 14f).coerceIn(1f, 200f)
    val weightRaw = svgAttr(props, "font-weight").orEmpty().lowercase()
    val bold = weightRaw == "bold" || (weightRaw.toIntOrNull() ?: 400) >= 600
    val italic = svgAttr(props, "font-style")?.lowercase() == "italic"
    val styleBits = when {
        bold && italic -> Typeface.BOLD_ITALIC
        bold -> Typeface.BOLD
        italic -> Typeface.ITALIC
        else -> Typeface.NORMAL
    }
    val familyRaw = svgAttr(props, "font-family").orEmpty().lowercase()
    val baseFamily = when {
        "mono" in familyRaw || "menlo" in familyRaw || "courier" in familyRaw -> Typeface.MONOSPACE
        "serif" in familyRaw && "sans" !in familyRaw -> Typeface.SERIF
        else -> Typeface.SANS_SERIF
    }
    val colorArgb = when (paint.fill) {
        SvgPaintColor.None -> resolveColorArgb(SvgPaintColor.Current, paint, currentColorArgb, paint.opacity)
        else -> resolveColorArgb(paint.fill, paint, currentColorArgb, paint.opacity * paint.fillOpacity)
    } ?: currentColorArgb
    if (((colorArgb ushr 24) and 0xFF) == 0) return 0f

    val textPaint = NativePaint(NativePaint.ANTI_ALIAS_FLAG).apply {
        color = colorArgb
        textSize = fontSize
        typeface = Typeface.create(baseFamily, styleBits)
        textAlign = when (anchor) {
            "middle" -> NativePaint.Align.CENTER
            "end" -> NativePaint.Align.RIGHT
            else -> NativePaint.Align.LEFT
        }
        val spacing = svgNumber(props, "letter-spacing", 0f)
        if (spacing != 0f && fontSize > 0f) {
            letterSpacing = (spacing / fontSize).coerceIn(-0.5f, 2f)
        }
    }
    canvas.drawText(text, x, y, textPaint)
    return textPaint.measureText(text)
}

private fun parseSvgPoints(raw: String): FloatArray {
    val nums = raw.split(Regex("[\\s,]+")).mapNotNull { it.toDoubleOrNull() }
    if (nums.size < 4) return FloatArray(0)
    val count = nums.size - (nums.size % 2)
    return FloatArray(count) { nums[it].toFloat() }
}

private fun parseSvgTransform(raw: String): Matrix? {
    val result = Matrix()
    var index = 0
    val len = raw.length
    fun skipSep() {
        while (index < len && (raw[index].isWhitespace() || raw[index] == ',')) index++
    }
    var matchedAny = false
    while (true) {
        skipSep()
        if (index >= len) break
        val nameStart = index
        while (index < len && raw[index].isLetter()) index++
        val name = raw.substring(nameStart, index)
        if (name.isEmpty()) return null
        skipSep()
        if (index >= len || raw[index] != '(') return null
        index++
        val bodyStart = index
        while (index < len && raw[index] != ')') index++
        if (index >= len) return null
        val body = raw.substring(bodyStart, index)
        index++
        val vals = body.split(Regex("[\\s,]+")).mapNotNull { it.toFloatOrNull() }
        val step = Matrix()
        when (name) {
            "translate" -> step.setTranslate(vals.getOrElse(0) { 0f }, vals.getOrElse(1) { 0f })
            "scale" -> {
                val sx = vals.getOrElse(0) { 1f }
                val sy = vals.getOrElse(1) { sx }
                step.setScale(sx, sy)
            }
            "rotate" -> {
                val deg = vals.getOrElse(0) { 0f }
                if (vals.size >= 3) step.setRotate(deg, vals[1], vals[2]) else step.setRotate(deg)
            }
            "skewX" -> step.setSkew(tan(vals.getOrElse(0) { 0f } * PI / 180.0).toFloat(), 0f)
            "skewY" -> step.setSkew(0f, tan(vals.getOrElse(0) { 0f } * PI / 180.0).toFloat())
            "matrix" -> {
                if (vals.size != 6) return null
                step.setValues(
                    floatArrayOf(
                        vals[0], vals[2], vals[4],
                        vals[1], vals[3], vals[5],
                        0f, 0f, 1f,
                    ),
                )
            }
        }
        result.preConcat(step)
        matchedAny = true
    }
    return if (matchedAny) result else null
}

/** Parses an SVG path `d` attribute (M/L/H/V/C/S/Q/T/A/Z, absolute & relative) into [NativePath]. */
internal fun parseSvgPath(raw: String): NativePath? {
    val path = NativePath()
    val len = raw.length
    var index = 0
    var curX = 0f
    var curY = 0f
    var startX = 0f
    var startY = 0f
    var lastCtrlX: Float? = null
    var lastCtrlY: Float? = null
    var lastCommand = ' '

    fun skipSep() {
        while (index < len && (raw[index].isWhitespace() || raw[index] == ',')) index++
    }

    fun readNumber(): Float? {
        skipSep()
        val start = index
        if (index < len && (raw[index] == '+' || raw[index] == '-')) index++
        var seenDot = false
        while (index < len) {
            val ch = raw[index]
            when {
                ch.isDigit() -> index++
                ch == '.' && !seenDot -> {
                    seenDot = true
                    index++
                }
                ch == 'e' || ch == 'E' -> {
                    index++
                    if (index < len && (raw[index] == '+' || raw[index] == '-')) index++
                }
                else -> break
            }
        }
        if (index == start) return null
        val value = raw.substring(start, index).toDoubleOrNull() ?: return null
        return if (value.isFinite()) value.toFloat() else null
    }

    fun readFlag(): Boolean? {
        skipSep()
        if (index >= len) return null
        val ch = raw[index]
        if (ch != '0' && ch != '1') return null
        index++
        return ch == '1'
    }

    while (true) {
        skipSep()
        if (index >= len) break
        val ch = raw[index]
        val isCmd = ch.isLetter()
        val cmd = if (isCmd) {
            index++
            ch
        } else {
            if (lastCommand == ' ') return null
            lastCommand
        }
        val rel = cmd.isLowerCase()
        when (cmd.uppercaseChar()) {
            'M' -> {
                val x = readNumber() ?: return null
                val y = readNumber() ?: return null
                curX = if (rel) curX + x else x
                curY = if (rel) curY + y else y
                path.moveTo(curX, curY)
                startX = curX
                startY = curY
                lastCtrlX = null
                lastCtrlY = null
                lastCommand = if (rel) 'l' else 'L'
                continue
            }
            'L' -> {
                val x = readNumber() ?: return null
                val y = readNumber() ?: return null
                curX = if (rel) curX + x else x
                curY = if (rel) curY + y else y
                path.lineTo(curX, curY)
                lastCtrlX = null
                lastCtrlY = null
            }
            'H' -> {
                val x = readNumber() ?: return null
                curX = if (rel) curX + x else x
                path.lineTo(curX, curY)
                lastCtrlX = null
                lastCtrlY = null
            }
            'V' -> {
                val y = readNumber() ?: return null
                curY = if (rel) curY + y else y
                path.lineTo(curX, curY)
                lastCtrlX = null
                lastCtrlY = null
            }
            'C' -> {
                val x1 = readNumber() ?: return null
                val y1 = readNumber() ?: return null
                val x2 = readNumber() ?: return null
                val y2 = readNumber() ?: return null
                val x = readNumber() ?: return null
                val y = readNumber() ?: return null
                val bx = if (rel) curX else 0f
                val by = if (rel) curY else 0f
                val c1x = bx + x1
                val c1y = by + y1
                val c2x = bx + x2
                val c2y = by + y2
                val ex = bx + x
                val ey = by + y
                path.cubicTo(c1x, c1y, c2x, c2y, ex, ey)
                lastCtrlX = c2x
                lastCtrlY = c2y
                curX = ex
                curY = ey
            }
            'S' -> {
                val x2 = readNumber() ?: return null
                val y2 = readNumber() ?: return null
                val x = readNumber() ?: return null
                val y = readNumber() ?: return null
                val bx = if (rel) curX else 0f
                val by = if (rel) curY else 0f
                val c1x = lastCtrlX?.let { 2f * curX - it } ?: curX
                val c1y = lastCtrlY?.let { 2f * curY - it } ?: curY
                val c2x = bx + x2
                val c2y = by + y2
                val ex = bx + x
                val ey = by + y
                path.cubicTo(c1x, c1y, c2x, c2y, ex, ey)
                lastCtrlX = c2x
                lastCtrlY = c2y
                curX = ex
                curY = ey
            }
            'Q' -> {
                val qx = readNumber() ?: return null
                val qy = readNumber() ?: return null
                val x = readNumber() ?: return null
                val y = readNumber() ?: return null
                val bx = if (rel) curX else 0f
                val by = if (rel) curY else 0f
                val cx = bx + qx
                val cy = by + qy
                val ex = bx + x
                val ey = by + y
                path.quadTo(cx, cy, ex, ey)
                lastCtrlX = cx
                lastCtrlY = cy
                curX = ex
                curY = ey
            }
            'T' -> {
                val x = readNumber() ?: return null
                val y = readNumber() ?: return null
                val bx = if (rel) curX else 0f
                val by = if (rel) curY else 0f
                val cx = lastCtrlX?.let { 2f * curX - it } ?: curX
                val cy = lastCtrlY?.let { 2f * curY - it } ?: curY
                val ex = bx + x
                val ey = by + y
                path.quadTo(cx, cy, ex, ey)
                lastCtrlX = cx
                lastCtrlY = cy
                curX = ex
                curY = ey
            }
            'A' -> {
                val rx = readNumber() ?: return null
                val ry = readNumber() ?: return null
                val rot = readNumber() ?: return null
                val largeArc = readFlag() ?: return null
                val sweep = readFlag() ?: return null
                val x = readNumber() ?: return null
                val y = readNumber() ?: return null
                val ex = if (rel) curX + x else x
                val ey = if (rel) curY + y else y
                appendSvgArc(path, curX.toDouble(), curY.toDouble(), ex.toDouble(), ey.toDouble(), rx.toDouble(), ry.toDouble(), rot.toDouble(), largeArc, sweep)
                curX = ex
                curY = ey
                lastCtrlX = null
                lastCtrlY = null
            }
            'Z' -> {
                path.close()
                curX = startX
                curY = startY
                lastCtrlX = null
                lastCtrlY = null
                lastCommand = ' '
                continue
            }
            else -> return null
        }
        if (isCmd) lastCommand = cmd
    }
    return path
}

/** Endpoint-to-center arc conversion (SVG 1.1 F.6.5) into cubic Bézier segments. */
private fun appendSvgArc(
    path: NativePath,
    x0: Double,
    y0: Double,
    x1: Double,
    y1: Double,
    rawRx: Double,
    rawRy: Double,
    rotationDeg: Double,
    largeArc: Boolean,
    sweep: Boolean,
) {
    var rx = abs(rawRx)
    var ry = abs(rawRy)
    if (rx == 0.0 || ry == 0.0 || (x0 == x1 && y0 == y1)) {
        path.lineTo(x1.toFloat(), y1.toFloat())
        return
    }
    val phi = rotationDeg * PI / 180.0
    val cosPhi = cos(phi)
    val sinPhi = sin(phi)
    val dx = (x0 - x1) / 2.0
    val dy = (y0 - y1) / 2.0
    val x1p = cosPhi * dx + sinPhi * dy
    val y1p = -sinPhi * dx + cosPhi * dy
    val lambda = (x1p * x1p) / (rx * rx) + (y1p * y1p) / (ry * ry)
    if (lambda > 1.0) {
        val scale = sqrt(lambda)
        rx *= scale
        ry *= scale
    }
    val num = rx * rx * ry * ry - rx * rx * y1p * y1p - ry * ry * x1p * x1p
    val den = rx * rx * y1p * y1p + ry * ry * x1p * x1p
    val coeff = sqrt(max(0.0, num / max(den, 1e-6))) * if (largeArc == sweep) -1.0 else 1.0
    val cxp = coeff * rx * y1p / ry
    val cyp = -coeff * ry * x1p / rx
    val cx = cosPhi * cxp - sinPhi * cyp + (x0 + x1) / 2.0
    val cy = sinPhi * cxp + cosPhi * cyp + (y0 + y1) / 2.0

    fun angle(ux: Double, uy: Double, vx: Double, vy: Double): Double {
        val dot = ux * vx + uy * vy
        val mag = sqrt((ux * ux + uy * uy) * (vx * vx + vy * vy))
        val ratio = (dot / max(mag, 1e-6)).coerceIn(-1.0, 1.0)
        val sign = if (ux * vy - uy * vx < 0.0) -1.0 else 1.0
        return sign * acos(ratio)
    }

    val startAngle = angle(1.0, 0.0, (x1p - cxp) / rx, (y1p - cyp) / ry)
    var delta = angle((x1p - cxp) / rx, (y1p - cyp) / ry, (-x1p - cxp) / rx, (-y1p - cyp) / ry)
    if (!sweep && delta > 0.0) delta -= 2.0 * PI
    if (sweep && delta < 0.0) delta += 2.0 * PI
    val segments = max(1, ceil(abs(delta) / (PI / 2.0)).toInt())
    val step = delta / segments
    var theta = startAngle
    for (i in 0 until segments) {
        val next = theta + step
        val t = tan(step / 2.0)
        val alpha = sin(step) * (sqrt(4.0 + 3.0 * t * t) - 1.0) / 3.0
        val p1x = cosPhi * (rx * cos(theta)) - sinPhi * (ry * sin(theta)) + cx
        val p1y = sinPhi * (rx * cos(theta)) + cosPhi * (ry * sin(theta)) + cy
        val p2x = cosPhi * (rx * cos(next)) - sinPhi * (ry * sin(next)) + cx
        val p2y = sinPhi * (rx * cos(next)) + cosPhi * (ry * sin(next)) + cy
        val d1x = cosPhi * (-rx * sin(theta)) - sinPhi * (ry * cos(theta))
        val d1y = sinPhi * (-rx * sin(theta)) + cosPhi * (ry * cos(theta))
        val d2x = cosPhi * (-rx * sin(next)) - sinPhi * (ry * cos(next))
        val d2y = sinPhi * (-rx * sin(next)) + cosPhi * (ry * cos(next))
        path.cubicTo(
            (p1x + alpha * d1x).toFloat(),
            (p1y + alpha * d1y).toFloat(),
            (p2x - alpha * d2x).toFloat(),
            (p2y - alpha * d2y).toFloat(),
            p2x.toFloat(),
            p2y.toFloat(),
        )
        theta = next
    }
}
