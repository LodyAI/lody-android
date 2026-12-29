package app.lody.android.chat.genui

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin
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

private val InteractiveSvgTags = setOf("g", "rect", "circle", "ellipse", "line", "polyline", "polygon", "path", "svg:text")

/** Collects interactive shape regions in paint order; hit-testing checks in reverse order so top-most wins. */
internal fun collectSvgHitRegions(root: GenuiRenderedNode.Element): List<SvgHitRegion> {
    val out = ArrayList<SvgHitRegion>()
    fun walk(
        node: GenuiRenderedNode,
        inheritedTransform: SvgAffine2D,
        inheritedHandler: GenuiValue.FunctionRef?,
    ) {
        if (node !is GenuiRenderedNode.Element) return
        if (node.tag == "defs" || node.tag == "clipPath" || node.tag == "marker") return
        val localTransform = parseSvgAffineTransform(node.props.genuiOptionalString("transform"))
        val combined = inheritedTransform.concat(localTransform)
        val ownHandler = if (node.tag in InteractiveSvgTags) node.props.genuiFunction("onClick") else null
        val activeHandler = ownHandler ?: inheritedHandler

        if (activeHandler != null && node.tag != "g" && node.tag != "svg") {
            buildShapeHitRegion(node, combined, activeHandler)?.let(out::add)
        }
        for (child in node.children) {
            walk(child, combined, activeHandler)
        }
    }
    for (child in root.children) walk(child, SvgAffine2D.Identity, null)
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
            val strokeW = max(svgAttrDouble(props, "stroke-width", 2.0), 8.0)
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
            var minX = Double.POSITIVE_INFINITY
            var minY = Double.POSITIVE_INFINITY
            var maxX = Double.NEGATIVE_INFINITY
            var maxY = Double.NEGATIVE_INFINITY
            var i = 0
            while (i + 1 < nums.size) {
                minX = min(minX, nums[i]); maxX = max(maxX, nums[i])
                minY = min(minY, nums[i + 1]); maxY = max(maxY, nums[i + 1])
                i += 2
            }
            SvgHitRegion.BoundsRegion(minX - 4.0, minY - 4.0, maxX + 4.0, maxY + 4.0, handler, inv)
        }
        "path" -> {
            val d = props.genuiString("d")
            val bounds = computePathApproximateBounds(d) ?: return null
            SvgHitRegion.BoundsRegion(bounds[0] - 4.0, bounds[1] - 4.0, bounds[2] + 4.0, bounds[3] + 4.0, handler, inv)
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

private fun computePathApproximateBounds(d: String): DoubleArray? {
    val nums = NumberPattern.findAll(d).mapNotNull { it.value.toDoubleOrNull()?.takeIf { n -> n.isFinite() } }.toList()
    if (nums.size < 2) return null
    var minX = Double.POSITIVE_INFINITY
    var minY = Double.POSITIVE_INFINITY
    var maxX = Double.NEGATIVE_INFINITY
    var maxY = Double.NEGATIVE_INFINITY
    var i = 0
    while (i + 1 < nums.size) {
        minX = min(minX, nums[i]); maxX = max(maxX, nums[i])
        minY = min(minY, nums[i + 1]); maxY = max(maxY, nums[i + 1])
        i += 2
    }
    if (!minX.isFinite() || !minY.isFinite()) return null
    return doubleArrayOf(minX, minY, maxX, maxY)
}
