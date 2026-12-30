package app.lody.android.chat.genui

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Pure 2D affine matrix `[a c e; b d f; 0 0 1]` used for JVM-testable SVG hit-testing. */
internal data class SvgAffine2D(
    val a: Double = 1.0,
    val b: Double = 0.0,
    val c: Double = 0.0,
    val d: Double = 1.0,
    val e: Double = 0.0,
    val f: Double = 0.0,
) {
    fun concat(other: SvgAffine2D): SvgAffine2D = SvgAffine2D(
        a = a * other.a + c * other.b,
        b = b * other.a + d * other.b,
        c = a * other.c + c * other.d,
        d = b * other.c + d * other.d,
        e = a * other.e + c * other.f + e,
        f = b * other.e + d * other.f + f,
    )

    fun invert(): SvgAffine2D? {
        val det = a * d - b * c
        if (!det.isFinite() || abs(det) < 1e-9) return null
        val invDet = 1.0 / det
        return SvgAffine2D(
            a = d * invDet,
            b = -b * invDet,
            c = -c * invDet,
            d = a * invDet,
            e = (c * f - d * e) * invDet,
            f = (b * e - a * f) * invDet,
        )
    }

    fun mapPoint(x: Double, y: Double): Pair<Double, Double> =
        (a * x + c * y + e) to (b * x + d * y + f)

    companion object {
        val Identity = SvgAffine2D()

        fun translate(tx: Double, ty: Double) = SvgAffine2D(e = tx, f = ty)

        fun scale(sx: Double, sy: Double) = SvgAffine2D(a = sx, d = sy)

        fun rotate(deg: Double, cx: Double = 0.0, cy: Double = 0.0): SvgAffine2D {
            val rad = deg * PI / 180.0
            val cosR = cos(rad)
            val sinR = sin(rad)
            val rot = SvgAffine2D(a = cosR, b = sinR, c = -sinR, d = cosR)
            return if (cx == 0.0 && cy == 0.0) rot else translate(cx, cy).concat(rot).concat(translate(-cx, -cy))
        }

        fun skewX(deg: Double) = SvgAffine2D(c = tan(deg * PI / 180.0))

        fun skewY(deg: Double) = SvgAffine2D(b = tan(deg * PI / 180.0))
    }
}

private val TransformCommandPattern = Regex("([a-zA-Z]+)\\s*\\(([^)]*)\\)")
private val NumberPattern = Regex("-?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][+-]?\\d+)?")

internal fun parseSvgAffineTransform(raw: String?): SvgAffine2D {
    if (raw.isNullOrBlank()) return SvgAffine2D.Identity
    var result = SvgAffine2D.Identity
    for (match in TransformCommandPattern.findAll(raw)) {
        val op = match.groupValues[1].lowercase()
        val args = NumberPattern.findAll(match.groupValues[2])
            .mapNotNull { it.value.toDoubleOrNull()?.takeIf { n -> n.isFinite() } }
            .toList()
        val next = when (op) {
            "translate" -> if (args.isNotEmpty()) SvgAffine2D.translate(args[0], args.getOrElse(1) { 0.0 }) else null
            "scale" -> if (args.isNotEmpty()) SvgAffine2D.scale(args[0], args.getOrElse(1) { args[0] }) else null
            "rotate" -> when {
                args.size >= 3 -> SvgAffine2D.rotate(args[0], args[1], args[2])
                args.isNotEmpty() -> SvgAffine2D.rotate(args[0])
                else -> null
            }
            "skewx" -> args.firstOrNull()?.let(SvgAffine2D::skewX)
            "skewy" -> args.firstOrNull()?.let(SvgAffine2D::skewY)
            "matrix" -> if (args.size >= 6) SvgAffine2D(args[0], args[1], args[2], args[3], args[4], args[5]) else null
            else -> null
        }
        if (next != null) result = result.concat(next)
    }
    return result
}

/** Projects pixel coordinates inside an `<svg>` Canvas into `viewBox` coordinates (matching desktop `extractSvgPointerPoint`). */
internal data class SvgViewportProjection(
    val viewBoxX: Float,
    val viewBoxY: Float,
    val viewBoxWidth: Float,
    val viewBoxHeight: Float,
    val preserveAspectRatioNone: Boolean = false,
    val leftAligned: Boolean = false,
) {
    fun project(px: Float, py: Float, widthPx: Float, heightPx: Float): Pair<Double, Double>? {
        if (widthPx <= 0f || heightPx <= 0f || viewBoxWidth <= 0f || viewBoxHeight <= 0f) return null
        val vx: Double
        val vy: Double
        if (preserveAspectRatioNone) {
            vx = viewBoxX + (px / widthPx) * viewBoxWidth.toDouble()
            vy = viewBoxY + (py / heightPx) * viewBoxHeight.toDouble()
        } else {
            val scale = min(widthPx / viewBoxWidth, heightPx / viewBoxHeight).toDouble()
            if (scale <= 0.0) return null
            val offsetX = if (leftAligned) 0.0 else (widthPx - viewBoxWidth * scale) / 2.0
            val offsetY = (heightPx - viewBoxHeight * scale) / 2.0
            vx = viewBoxX + (px - offsetX) / scale
            vy = viewBoxY + (py - offsetY) / scale
        }
        return roundCoord(vx) to roundCoord(vy)
    }

    private fun roundCoord(value: Double): Double = round(value * 100.0) / 100.0
}

internal fun svgPointerEventArg(x: Double, y: Double, pressed: Boolean): Map<String, Any> =
    mapOf("x" to x, "y" to y, "pressed" to pressed)

/** Hit-testable interactive region produced by an SVG shape or group carrying `onClick`. */
internal sealed interface SvgHitRegion {
    val handler: GenuiValue.FunctionRef
    val inverseTransform: SvgAffine2D?

    fun contains(vx: Double, vy: Double): Boolean {
        val inv = inverseTransform ?: return false
        val (lx, ly) = inv.mapPoint(vx, vy)
        return containsLocal(lx, ly)
    }

    fun containsLocal(lx: Double, ly: Double): Boolean

    data class RectRegion(
        val x: Double,
        val y: Double,
        val width: Double,
        val height: Double,
        override val handler: GenuiValue.FunctionRef,
        override val inverseTransform: SvgAffine2D?,
    ) : SvgHitRegion {
        override fun containsLocal(lx: Double, ly: Double): Boolean =
            lx >= x && lx <= x + width && ly >= y && ly <= y + height
    }

    data class CircleRegion(
        val cx: Double,
        val cy: Double,
        val r: Double,
        override val handler: GenuiValue.FunctionRef,
        override val inverseTransform: SvgAffine2D?,
    ) : SvgHitRegion {
        override fun containsLocal(lx: Double, ly: Double): Boolean =
            hypot(lx - cx, ly - cy) <= max(r, 4.0)
    }

    data class EllipseRegion(
        val cx: Double,
        val cy: Double,
        val rx: Double,
        val ry: Double,
        override val handler: GenuiValue.FunctionRef,
        override val inverseTransform: SvgAffine2D?,
    ) : SvgHitRegion {
        override fun containsLocal(lx: Double, ly: Double): Boolean {
            val erx = max(rx, 4.0)
            val ery = max(ry, 4.0)
            val dx = (lx - cx) / erx
            val dy = (ly - cy) / ery
            return dx * dx + dy * dy <= 1.0
        }
    }

    data class LineRegion(
        val x1: Double,
        val y1: Double,
        val x2: Double,
        val y2: Double,
        val hitRadius: Double,
        override val handler: GenuiValue.FunctionRef,
        override val inverseTransform: SvgAffine2D?,
    ) : SvgHitRegion {
        override fun containsLocal(lx: Double, ly: Double): Boolean {
            val dx = x2 - x1
            val dy = y2 - y1
            val lenSq = dx * dx + dy * dy
            val dist = if (lenSq <= 1e-9) {
                hypot(lx - x1, ly - y1)
            } else {
                val t = (((lx - x1) * dx + (ly - y1) * dy) / lenSq).coerceIn(0.0, 1.0)
                hypot(lx - (x1 + t * dx), ly - (y1 + t * dy))
            }
            return dist <= hitRadius
        }
    }

    data class PathRegion(
        val subpaths: List<SvgSubpath>,
        val filled: Boolean,
        val fillEvenOdd: Boolean,
        val stroked: Boolean,
        val strokeHitRadius: Double,
        val minX: Double,
        val minY: Double,
        val maxX: Double,
        val maxY: Double,
        override val handler: GenuiValue.FunctionRef,
        override val inverseTransform: SvgAffine2D?,
    ) : SvgHitRegion {
        override fun containsLocal(lx: Double, ly: Double): Boolean {
            val pad = if (stroked) strokeHitRadius else 1e-6
            if (lx < minX - pad || lx > maxX + pad || ly < minY - pad || ly > maxY + pad) {
                return false
            }
            if (filled && pointInSvgSubpaths(subpaths, lx, ly, fillEvenOdd)) {
                return true
            }
            if (stroked && pointNearSvgSubpaths(subpaths, lx, ly, strokeHitRadius)) {
                return true
            }
            return false
        }
    }

    data class BoundsRegion(
        val minX: Double,
        val minY: Double,
        val maxX: Double,
        val maxY: Double,
        override val handler: GenuiValue.FunctionRef,
        override val inverseTransform: SvgAffine2D?,
    ) : SvgHitRegion {
        override fun containsLocal(lx: Double, ly: Double): Boolean =
            lx >= minX && lx <= maxX && ly >= minY && ly <= maxY
    }
}

internal data class SvgSubpath(
    val points: List<Pair<Double, Double>>,
    val closed: Boolean,
)

/** Geometry sink shared by [parseSvgPath] (Canvas drawing) and [buildShapeHitRegion] (pure-JVM hit-testing). */
internal interface SvgPathSink {
    fun moveTo(x: Double, y: Double)
    fun lineTo(x: Double, y: Double)
    fun quadTo(cx: Double, cy: Double, x: Double, y: Double)
    fun cubicTo(c1x: Double, c1y: Double, c2x: Double, c2y: Double, x: Double, y: Double)
    fun close()
}

private data class SvgHitPaint(
    val fillNone: Boolean = false,
    val strokePresent: Boolean = false,
    val strokeWidth: Double = 1.0,
    val fillEvenOdd: Boolean = false,
)

private fun resolveHitPaint(props: Map<String, GenuiValue>, inherited: SvgHitPaint): SvgHitPaint {
    val fillNone = if ("fill" in props) {
        val v = props.genuiOptionalString("fill")?.trim()?.lowercase()
        v == "none" || v == "transparent"
    } else {
        inherited.fillNone
    }
    val strokePresent = if ("stroke" in props) {
        val v = props.genuiOptionalString("stroke")?.trim()?.lowercase()
        !(v.isNullOrEmpty() || v == "none" || v == "transparent")
    } else {
        inherited.strokePresent
    }
    val strokeWidth = if ("stroke-width" in props) {
        max(0.0, svgAttrDouble(props, "stroke-width", 1.0))
    } else {
        inherited.strokeWidth
    }
    val fillEvenOdd = when (props.genuiOptionalString("fill-rule")?.trim()?.lowercase()) {
        "evenodd" -> true
        "nonzero" -> false
        else -> inherited.fillEvenOdd
    }
    return SvgHitPaint(
        fillNone = fillNone,
        strokePresent = strokePresent,
        strokeWidth = strokeWidth,
        fillEvenOdd = fillEvenOdd,
    )
}

private val InteractiveSvgTags = setOf("g", "rect", "circle", "ellipse", "line", "polyline", "polygon", "path", "svg:text")

/** Collects interactive shape regions in paint order; hit-testing checks in reverse order so top-most wins. */
internal fun collectSvgHitRegions(root: GenuiRenderedNode.Element): List<SvgHitRegion> {
    val out = ArrayList<SvgHitRegion>()
    val rootPaint = resolveHitPaint(root.props, SvgHitPaint())
    fun walk(
        node: GenuiRenderedNode,
        inheritedTransform: SvgAffine2D,
        inheritedPaint: SvgHitPaint,
        inheritedHandler: GenuiValue.FunctionRef?,
    ) {
        if (node !is GenuiRenderedNode.Element) return
        if (node.tag == "defs" || node.tag == "clipPath" || node.tag == "marker") return
        val localTransform = parseSvgAffineTransform(node.props.genuiOptionalString("transform"))
        val combined = inheritedTransform.concat(localTransform)
        val paint = resolveHitPaint(node.props, inheritedPaint)
        val ownHandler = if (node.tag in InteractiveSvgTags) node.props.genuiFunction("onClick") else null
        val activeHandler = ownHandler ?: inheritedHandler

        if (activeHandler != null && node.tag != "g" && node.tag != "svg") {
            buildShapeHitRegion(node, combined, paint, activeHandler)?.let(out::add)
        }
        for (child in node.children) {
            walk(child, combined, paint, activeHandler)
        }
    }
    for (child in root.children) walk(child, SvgAffine2D.Identity, rootPaint, null)
    return out
}

internal fun hitTestSvgRegions(regions: List<SvgHitRegion>, vx: Double, vy: Double): GenuiValue.FunctionRef? {
    for (i in regions.indices.reversed()) {
        val region = regions[i]
        if (region.contains(vx, vy)) return region.handler
    }
    return null
}

private fun svgAttrDouble(props: Map<String, GenuiValue>, key: String, default: Double = 0.0): Double =
    when (val v = props[key]) {
        is GenuiValue.Number -> if (v.value.isFinite()) v.value else default
        is GenuiValue.Text -> v.value.trim().removeSuffix("px").toDoubleOrNull()?.takeIf { it.isFinite() } ?: default
        else -> default
    }

private fun buildShapeHitRegion(
    node: GenuiRenderedNode.Element,
    transform: SvgAffine2D,
    paint: SvgHitPaint,
    handler: GenuiValue.FunctionRef,
): SvgHitRegion? {
    val props = node.props
    val inv = transform.invert() ?: return null
    return when (node.tag) {
        "rect" -> {
            val w = svgAttrDouble(props, "width")
            val h = svgAttrDouble(props, "height")
            if (w <= 0.0 || h <= 0.0) return null
            SvgHitRegion.RectRegion(svgAttrDouble(props, "x"), svgAttrDouble(props, "y"), w, h, handler, inv)
        }
        "circle" -> {
            val r = svgAttrDouble(props, "r")
            if (r <= 0.0) return null
            SvgHitRegion.CircleRegion(svgAttrDouble(props, "cx"), svgAttrDouble(props, "cy"), r, handler, inv)
        }
        "ellipse" -> {
            val rx = svgAttrDouble(props, "rx")
            val ry = svgAttrDouble(props, "ry")
            if (rx <= 0.0 || ry <= 0.0) return null
            SvgHitRegion.EllipseRegion(svgAttrDouble(props, "cx"), svgAttrDouble(props, "cy"), rx, ry, handler, inv)
        }
        "line" -> {
            val strokeW = max(svgAttrDouble(props, "stroke-width", paint.strokeWidth), 8.0)
            SvgHitRegion.LineRegion(
                svgAttrDouble(props, "x1"),
                svgAttrDouble(props, "y1"),
                svgAttrDouble(props, "x2"),
                svgAttrDouble(props, "y2"),
                hitRadius = strokeW / 2.0 + 4.0,
                handler = handler,
                inverseTransform = inv,
            )
        }
        "polyline", "polygon" -> {
            val nums = NumberPattern.findAll(props.genuiString("points"))
                .mapNotNull { it.value.toDoubleOrNull()?.takeIf { n -> n.isFinite() } }
                .toList()
            if (nums.size < 4) return null
            val pts = ArrayList<Pair<Double, Double>>(nums.size / 2)
            var i = 0
            while (i + 1 < nums.size) {
                pts.add(nums[i] to nums[i + 1])
                i += 2
            }
            val isPolygon = node.tag == "polygon"
            val filled = if (isPolygon) !paint.fillNone else ("fill" in props && !paint.fillNone)
            val stroked = if (isPolygon) {
                paint.strokePresent && paint.strokeWidth > 0.0
            } else {
                if ("stroke" in props) paint.strokePresent && paint.strokeWidth > 0.0 else true
            }
            buildPathRegion(
                subpaths = listOf(SvgSubpath(pts, closed = isPolygon)),
                filled = filled,
                fillEvenOdd = paint.fillEvenOdd,
                stroked = stroked,
                strokeWidth = paint.strokeWidth,
                handler = handler,
                inverseTransform = inv,
            )
        }
        "path" -> {
            val d = props.genuiString("d")
            val sink = FlatteningSvgPathSink()
            if (!parseSvgPathCommands(d, sink)) return null
            val subpaths = sink.finish()
            val filled = !paint.fillNone
            val stroked = paint.strokePresent && paint.strokeWidth > 0.0
            buildPathRegion(
                subpaths = subpaths,
                filled = filled,
                fillEvenOdd = paint.fillEvenOdd,
                stroked = stroked,
                strokeWidth = paint.strokeWidth,
                handler = handler,
                inverseTransform = inv,
            )
        }
        "svg:text" -> {
            val text = node.plainText
            if (text.isEmpty()) return null
            val fontSize = svgAttrDouble(props, "font-size", 12.0).coerceIn(6.0, 72.0)
            val width = max(fontSize, text.length * fontSize * 0.6)
            val x = svgAttrDouble(props, "x")
            val y = svgAttrDouble(props, "y")
            val minX = when (props.genuiOptionalString("text-anchor")?.lowercase()) {
                "middle" -> x - width / 2.0
                "end" -> x - width
                else -> x
            }
            SvgHitRegion.BoundsRegion(minX - 4.0, y - fontSize, minX + width + 4.0, y + fontSize * 0.35, handler, inv)
        }
        else -> null
    }
}

private fun buildPathRegion(
    subpaths: List<SvgSubpath>,
    filled: Boolean,
    fillEvenOdd: Boolean,
    stroked: Boolean,
    strokeWidth: Double,
    handler: GenuiValue.FunctionRef,
    inverseTransform: SvgAffine2D,
): SvgHitRegion.PathRegion? {
    if (subpaths.isEmpty() || (!filled && !stroked)) return null
    var minX = Double.POSITIVE_INFINITY
    var minY = Double.POSITIVE_INFINITY
    var maxX = Double.NEGATIVE_INFINITY
    var maxY = Double.NEGATIVE_INFINITY
    for (sp in subpaths) {
        for ((x, y) in sp.points) {
            minX = min(minX, x); maxX = max(maxX, x)
            minY = min(minY, y); maxY = max(maxY, y)
        }
    }
    if (!minX.isFinite() || !minY.isFinite()) return null
    val hitRadius = max(strokeWidth, 8.0) / 2.0 + 4.0
    return SvgHitRegion.PathRegion(
        subpaths = subpaths,
        filled = filled,
        fillEvenOdd = fillEvenOdd,
        stroked = stroked,
        strokeHitRadius = hitRadius,
        minX = minX,
        minY = minY,
        maxX = maxX,
        maxY = maxY,
        handler = handler,
        inverseTransform = inverseTransform,
    )
}

private class FlatteningSvgPathSink(
    private val curveSteps: Int = 16,
) : SvgPathSink {
    private val subpaths = ArrayList<SvgSubpath>()
    private var current = ArrayList<Pair<Double, Double>>()
    private var curX = 0.0
    private var curY = 0.0
    private var startX = 0.0
    private var startY = 0.0

    override fun moveTo(x: Double, y: Double) {
        flush(closed = false)
        current = ArrayList()
        current.add(x to y)
        curX = x
        curY = y
        startX = x
        startY = y
    }

    override fun lineTo(x: Double, y: Double) {
        if (current.isEmpty()) current.add(curX to curY)
        current.add(x to y)
        curX = x
        curY = y
    }

    override fun quadTo(cx: Double, cy: Double, x: Double, y: Double) {
        if (current.isEmpty()) current.add(curX to curY)
        val x0 = curX
        val y0 = curY
        for (step in 1..curveSteps) {
            val t = step.toDouble() / curveSteps
            val mt = 1.0 - t
            val px = mt * mt * x0 + 2.0 * mt * t * cx + t * t * x
            val py = mt * mt * y0 + 2.0 * mt * t * cy + t * t * y
            current.add(px to py)
        }
        curX = x
        curY = y
    }

    override fun cubicTo(c1x: Double, c1y: Double, c2x: Double, c2y: Double, x: Double, y: Double) {
        if (current.isEmpty()) current.add(curX to curY)
        val x0 = curX
        val y0 = curY
        for (step in 1..curveSteps) {
            val t = step.toDouble() / curveSteps
            val mt = 1.0 - t
            val mt2 = mt * mt
            val t2 = t * t
            val px = mt2 * mt * x0 + 3.0 * mt2 * t * c1x + 3.0 * mt * t2 * c2x + t2 * t * x
            val py = mt2 * mt * y0 + 3.0 * mt2 * t * c1y + 3.0 * mt * t2 * c2y + t2 * t * y
            current.add(px to py)
        }
        curX = x
        curY = y
    }

    override fun close() {
        flush(closed = true)
        curX = startX
        curY = startY
    }

    fun finish(): List<SvgSubpath> {
        flush(closed = false)
        return subpaths
    }

    private fun flush(closed: Boolean) {
        if (current.size >= 2) {
            subpaths.add(SvgSubpath(current, closed = closed))
        }
        current = ArrayList()
    }
}

private fun pointToSegmentDistance(
    px: Double,
    py: Double,
    x1: Double,
    y1: Double,
    x2: Double,
    y2: Double,
): Double {
    val dx = x2 - x1
    val dy = y2 - y1
    val lenSq = dx * dx + dy * dy
    if (lenSq <= 1e-12) return hypot(px - x1, py - y1)
    val t = (((px - x1) * dx + (py - y1) * dy) / lenSq).coerceIn(0.0, 1.0)
    return hypot(px - (x1 + t * dx), py - (y1 + t * dy))
}

private fun crossProduct(
    x0: Double,
    y0: Double,
    x1: Double,
    y1: Double,
    px: Double,
    py: Double,
): Double = (x1 - x0) * (py - y0) - (px - x0) * (y1 - y0)

private fun pointInSvgSubpaths(
    subpaths: List<SvgSubpath>,
    px: Double,
    py: Double,
    evenOdd: Boolean,
): Boolean {
    var inside = false
    var winding = 0
    for (sp in subpaths) {
        val pts = sp.points
        val n = pts.size
        if (n < 3) continue
        for (i in 0 until n) {
            val (x0, y0) = pts[i]
            val (x1, y1) = pts[(i + 1) % n]
            if (pointToSegmentDistance(px, py, x0, y0, x1, y1) <= 1e-6) return true
            if (evenOdd) {
                if ((y0 > py) != (y1 > py)) {
                    val xIntersect = x0 + (py - y0) * (x1 - x0) / (y1 - y0)
                    if (px < xIntersect) inside = !inside
                }
            } else {
                if (y0 <= py) {
                    if (y1 > py && crossProduct(x0, y0, x1, y1, px, py) > 0.0) winding++
                } else {
                    if (y1 <= py && crossProduct(x0, y0, x1, y1, px, py) < 0.0) winding--
                }
            }
        }
    }
    return if (evenOdd) inside else winding != 0
}

private fun pointNearSvgSubpaths(
    subpaths: List<SvgSubpath>,
    px: Double,
    py: Double,
    hitRadius: Double,
): Boolean {
    for (sp in subpaths) {
        val pts = sp.points
        val n = pts.size
        if (n < 2) continue
        for (i in 0 until n - 1) {
            val (x0, y0) = pts[i]
            val (x1, y1) = pts[i + 1]
            if (pointToSegmentDistance(px, py, x0, y0, x1, y1) <= hitRadius) return true
        }
        if (sp.closed && n >= 3) {
            val (x0, y0) = pts[n - 1]
            val (x1, y1) = pts[0]
            if (pointToSegmentDistance(px, py, x0, y0, x1, y1) <= hitRadius) return true
        }
    }
    return false
}

/**
 * Parses an SVG path `d` attribute (`M/L/H/V/C/S/Q/T/A/Z`, absolute & relative) and emits
 * geometry commands into [sink]. Shared by Canvas drawing and pure-JVM hit-testing so both
 * interpret path geometry identically.
 */
internal fun parseSvgPathCommands(raw: String, sink: SvgPathSink): Boolean {
    val len = raw.length
    var index = 0
    var curX = 0.0
    var curY = 0.0
    var startX = 0.0
    var startY = 0.0
    var lastCtrlX: Double? = null
    var lastCtrlY: Double? = null
    var lastCommand = ' '

    fun skipSep() {
        while (index < len && (raw[index].isWhitespace() || raw[index] == ',')) index++
    }

    fun readNumber(): Double? {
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
        return if (value.isFinite()) value else null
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
            if (lastCommand == ' ') return false
            lastCommand
        }
        val rel = cmd.isLowerCase()
        when (cmd.uppercaseChar()) {
            'M' -> {
                val x = readNumber() ?: return false
                val y = readNumber() ?: return false
                curX = if (rel) curX + x else x
                curY = if (rel) curY + y else y
                sink.moveTo(curX, curY)
                startX = curX
                startY = curY
                lastCtrlX = null
                lastCtrlY = null
                lastCommand = if (rel) 'l' else 'L'
                continue
            }
            'L' -> {
                val x = readNumber() ?: return false
                val y = readNumber() ?: return false
                curX = if (rel) curX + x else x
                curY = if (rel) curY + y else y
                sink.lineTo(curX, curY)
                lastCtrlX = null
                lastCtrlY = null
            }
            'H' -> {
                val x = readNumber() ?: return false
                curX = if (rel) curX + x else x
                sink.lineTo(curX, curY)
                lastCtrlX = null
                lastCtrlY = null
            }
            'V' -> {
                val y = readNumber() ?: return false
                curY = if (rel) curY + y else y
                sink.lineTo(curX, curY)
                lastCtrlX = null
                lastCtrlY = null
            }
            'C' -> {
                val x1 = readNumber() ?: return false
                val y1 = readNumber() ?: return false
                val x2 = readNumber() ?: return false
                val y2 = readNumber() ?: return false
                val x = readNumber() ?: return false
                val y = readNumber() ?: return false
                val bx = if (rel) curX else 0.0
                val by = if (rel) curY else 0.0
                val c1x = bx + x1
                val c1y = by + y1
                val c2x = bx + x2
                val c2y = by + y2
                val ex = bx + x
                val ey = by + y
                sink.cubicTo(c1x, c1y, c2x, c2y, ex, ey)
                lastCtrlX = c2x
                lastCtrlY = c2y
                curX = ex
                curY = ey
            }
            'S' -> {
                val x2 = readNumber() ?: return false
                val y2 = readNumber() ?: return false
                val x = readNumber() ?: return false
                val y = readNumber() ?: return false
                val bx = if (rel) curX else 0.0
                val by = if (rel) curY else 0.0
                val c1x = lastCtrlX?.let { 2.0 * curX - it } ?: curX
                val c1y = lastCtrlY?.let { 2.0 * curY - it } ?: curY
                val c2x = bx + x2
                val c2y = by + y2
                val ex = bx + x
                val ey = by + y
                sink.cubicTo(c1x, c1y, c2x, c2y, ex, ey)
                lastCtrlX = c2x
                lastCtrlY = c2y
                curX = ex
                curY = ey
            }
            'Q' -> {
                val qx = readNumber() ?: return false
                val qy = readNumber() ?: return false
                val x = readNumber() ?: return false
                val y = readNumber() ?: return false
                val bx = if (rel) curX else 0.0
                val by = if (rel) curY else 0.0
                val cx = bx + qx
                val cy = by + qy
                val ex = bx + x
                val ey = by + y
                sink.quadTo(cx, cy, ex, ey)
                lastCtrlX = cx
                lastCtrlY = cy
                curX = ex
                curY = ey
            }
            'T' -> {
                val x = readNumber() ?: return false
                val y = readNumber() ?: return false
                val bx = if (rel) curX else 0.0
                val by = if (rel) curY else 0.0
                val cx = lastCtrlX?.let { 2.0 * curX - it } ?: curX
                val cy = lastCtrlY?.let { 2.0 * curY - it } ?: curY
                val ex = bx + x
                val ey = by + y
                sink.quadTo(cx, cy, ex, ey)
                lastCtrlX = cx
                lastCtrlY = cy
                curX = ex
                curY = ey
            }
            'A' -> {
                val rx = readNumber() ?: return false
                val ry = readNumber() ?: return false
                val rot = readNumber() ?: return false
                val largeArc = readFlag() ?: return false
                val sweep = readFlag() ?: return false
                val x = readNumber() ?: return false
                val y = readNumber() ?: return false
                val ex = if (rel) curX + x else x
                val ey = if (rel) curY + y else y
                emitSvgArc(sink, curX, curY, ex, ey, rx, ry, rot, largeArc, sweep)
                curX = ex
                curY = ey
                lastCtrlX = null
                lastCtrlY = null
            }
            'Z' -> {
                sink.close()
                curX = startX
                curY = startY
                lastCtrlX = null
                lastCtrlY = null
                lastCommand = ' '
                continue
            }
            else -> return false
        }
        if (isCmd) lastCommand = cmd
    }
    return true
}

/** Endpoint-to-center arc conversion (SVG 1.1 F.6.5) into cubic Bézier segments. */
private fun emitSvgArc(
    sink: SvgPathSink,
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
        sink.lineTo(x1, y1)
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
        sink.cubicTo(
            p1x + alpha * d1x,
            p1y + alpha * d1y,
            p2x - alpha * d2x,
            p2y - alpha * d2y,
            p2x,
            p2y,
        )
        theta = next
    }
}
