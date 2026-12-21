package app.lody.android.chat.genui

import android.graphics.DashPathEffect
import android.graphics.Paint as NativePaint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.lody.android.designsystem.LodyTheme
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * `Mock` greyscale wireframe renderer computed from a nested `Mock:Col` / `Mock:Row` / `Mock:Box` /
 * `Mock:Cell` / `Mock:Lines` tree. Runs the same flex-measure and layout pass as Web `GenuiMock`
 * and iOS `GenuiMockView` and draws directly on a Compose [Canvas].
 */
@Composable
internal fun GenuiMockView(
    node: GenuiRenderedNode.Element,
    modifier: Modifier = Modifier,
) {
    val colors = LodyTheme.colors
    val isDark = colors.bgBase.luminance() < 0.5f
    val baseGray = if (isDark) Color(0xFFB3B3B3) else Color(0xFF64748B)
    val labelInk = colors.textPrimary
    val layout = remember(node) { computeMockLayout(node) }
    val ratio = (layout.canvasWidth / layout.canvasHeight).coerceIn(0.1f, 20f)
    val a11yModifier = Modifier.semantics {
        contentDescription = layout.ariaLabel
        role = Role.Image
    }
    val sizeModifier = if (layout.hasExplicitWidth) {
        Modifier.width(layout.canvasWidth.dp).aspectRatio(ratio)
    } else {
        Modifier.fillMaxWidth().aspectRatio(ratio)
    }

    Canvas(
        modifier = modifier
            .then(sizeModifier)
            .clipToBounds()
            .then(a11yModifier),
    ) {
        if (size.width <= 0f || size.height <= 0f || layout.canvasWidth <= 0f) return@Canvas
        val scale = min(size.width / layout.canvasWidth, size.height / layout.canvasHeight)
        val baseRgb = baseGray.toArgb() and 0x00FF_FFFF
        val inkArgb = labelInk.toArgb()

        drawIntoCanvas { composeCanvas ->
            val canvas = composeCanvas.nativeCanvas
            val saved = canvas.save()
            try {
                canvas.scale(scale, scale)

                val framePaint = NativePaint(NativePaint.ANTI_ALIAS_FLAG).apply {
                    style = NativePaint.Style.STROKE
                    strokeWidth = 1f
                    color = (0x80 shl 24) or baseRgb
                }
                val frameRect = RectF(
                    layout.padding,
                    layout.padding,
                    layout.canvasWidth - layout.padding,
                    layout.canvasHeight - layout.padding,
                )
                canvas.drawRoundRect(frameRect, 5f, 5f, framePaint)

                val fillPaint = NativePaint(NativePaint.ANTI_ALIAS_FLAG).apply {
                    style = NativePaint.Style.FILL
                }
                val dashPaint = NativePaint(NativePaint.ANTI_ALIAS_FLAG).apply {
                    style = NativePaint.Style.STROKE
                    strokeWidth = 1f
                    pathEffect = DashPathEffect(floatArrayOf(4f, 3f), 0f)
                }

                for (rect in layout.rects) {
                    val (opacity, dashed) = mockTone(rect.tone)
                    val alpha = (opacity * 255f).toInt().coerceIn(0, 255)
                    val box = RectF(rect.x, rect.y, rect.x + max(0f, rect.width), rect.y + max(0f, rect.height))
                    fillPaint.color = (alpha shl 24) or baseRgb
                    canvas.drawRoundRect(box, rect.radius, rect.radius, fillPaint)
                    if (dashed) {
                        dashPaint.color = (alpha shl 24) or baseRgb
                        canvas.drawRoundRect(box, rect.radius, rect.radius, dashPaint)
                    }
                }

                val textPaint = NativePaint(NativePaint.ANTI_ALIAS_FLAG).apply {
                    color = inkArgb
                    textAlign = NativePaint.Align.CENTER
                }
                for (label in layout.labels) {
                    if (label.clipIndex !in layout.rects.indices) continue
                    val box = layout.rects[label.clipIndex]
                    if (box.width <= 2f || box.height <= 2f) continue
                    textPaint.textSize = label.size
                    textPaint.typeface = Typeface.create(
                        Typeface.SANS_SERIF,
                        if (label.weight >= 600) Typeface.BOLD else Typeface.NORMAL,
                    )
                    val clipInset = min(2f, box.width / 4f)
                    val clipSaved = canvas.save()
                    try {
                        canvas.clipRect(
                            box.x + clipInset,
                            box.y,
                            box.x + max(clipInset, box.width - clipInset),
                            box.y + box.height,
                        )
                        canvas.drawText(label.text, label.x, label.y, textPaint)
                    } finally {
                        canvas.restoreToCount(clipSaved)
                    }
                }
            } finally {
                canvas.restoreToCount(saved)
            }
        }
    }
}

private enum class MockDir { Col, Row, Cell, Box, Lines }

private data class MockNode(
    val dir: MockDir,
    val props: Map<String, GenuiValue>,
    val children: List<MockNode>,
)

internal data class MockRect(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val tone: String,
    val radius: Float,
)

internal data class MockLabel(
    val x: Float,
    val y: Float,
    val size: Float,
    val weight: Int,
    val text: String,
    val clipIndex: Int,
)

internal data class MockLayout(
    val canvasWidth: Float,
    val canvasHeight: Float,
    val hasExplicitWidth: Boolean,
    val padding: Float,
    val ariaLabel: String,
    val rects: List<MockRect>,
    val labels: List<MockLabel>,
)

internal fun computeMockLayout(node: GenuiRenderedNode.Element): MockLayout {
    val props = node.props
    val pad = max(0.0, props.genuiNumber("pad", 4.0)).toFloat()
    val gap = max(0.0, props.genuiNumber("gap", 2.0)).toFloat()
    var roots = node.children.mapNotNull(::toMockNode)
    if (roots.size > 1) {
        roots = listOf(
            MockNode(
                dir = MockDir.Col,
                props = mapOf("pad" to GenuiValue.Number(0.0), "gap" to GenuiValue.Number(gap.toDouble())),
                children = roots,
            ),
        )
    }

    val explicitW = props.genuiOptionalNumber("w")?.takeIf { it > 0.0 }
    val explicitH = props.genuiOptionalNumber("h")?.takeIf { it > 0.0 }
    val hasExplicitWidth = explicitW != null
    val autoHeight = explicitH == null
    val rawW = explicitW?.toFloat() ?: 480f
    val rawH = when {
        explicitH != null -> explicitH.toFloat()
        roots.isNotEmpty() -> ceil(pad * 2f + measureMockHeight(roots.first()))
        else -> 132f
    }
    val canvasW = rawW.coerceIn(40f, 1200f)
    val canvasH = rawH.coerceIn(20f, 2400f)
    val rects = ArrayList<MockRect>()
    val labels = ArrayList<MockLabel>()
    for (root in roots) {
        layoutMock(
            node = root,
            x = pad,
            y = pad,
            width = max(0f, canvasW - pad * 2f),
            height = max(0f, canvasH - pad * 2f),
            autoHeight = autoHeight,
            rects = rects,
            labels = labels,
        )
    }
    return MockLayout(
        canvasWidth = canvasW,
        canvasHeight = canvasH,
        hasExplicitWidth = hasExplicitWidth,
        padding = pad,
        ariaLabel = props.genuiOptionalString("aria-label")?.takeIf { it.isNotBlank() } ?: "wireframe",
        rects = rects,
        labels = labels,
    )
}

private fun toMockNode(rendered: GenuiRenderedNode): MockNode? {
    if (rendered !is GenuiRenderedNode.Element) return null
    val dir = when (rendered.tag) {
        "Mock:Col" -> MockDir.Col
        "Mock:Row" -> MockDir.Row
        "Mock:Box" -> MockDir.Box
        "Mock:Cell" -> MockDir.Cell
        "Mock:Lines" -> MockDir.Lines
        else -> return null
    }
    return MockNode(dir, rendered.props, rendered.children.mapNotNull(::toMockNode))
}

private fun measureMockHeight(node: MockNode): Float {
    val p = node.props
    val explicit = p.genuiNumber("h", 0.0).toFloat()
    if (explicit > 0f) return explicit
    return when (node.dir) {
        MockDir.Box -> when {
            p.genuiOptionalString("hint").orEmpty().isNotEmpty() -> 62f
            p.genuiOptionalString("sub").orEmpty().isNotEmpty() -> 46f
            else -> 30f
        }
        MockDir.Cell -> 28f
        MockDir.Lines -> {
            val inset = p.genuiNumber("pad", 6.0).toFloat()
            val bar = p.genuiNumber("size", 7.0).toFloat()
            val count = max(1f, p.genuiNumber("count", 3.0).toFloat())
            inset * 2f + count * bar + max(0f, count - 1f) * 6f
        }
        MockDir.Row -> {
            val inset = p.genuiNumber("pad", 1.0).toFloat()
            val tallest = node.children.maxOfOrNull(::measureMockHeight) ?: 0f
            inset * 2f + max(28f, tallest)
        }
        MockDir.Col -> {
            val inset = p.genuiNumber("pad", 1.0).toFloat()
            if (node.children.isEmpty()) return 28f
            val childGap = p.genuiNumber("gap", 1.0).toFloat()
            val heights = node.children.map(::measureMockHeight)
            val usesFlex = node.children.any { child ->
                child.props.genuiNumber("h", 0.0) <= 0.0 && child.props["flex"] is GenuiValue.Number
            }
            val content = if (usesFlex) {
                var fixedSum = 0f
                var flexTotal = 0f
                var unit = 0f
                node.children.forEachIndexed { idx, child ->
                    val fixed = child.props.genuiNumber("h", 0.0).toFloat()
                    if (fixed > 0f) {
                        fixedSum += fixed
                    } else {
                        val flex = max(0f, child.props.genuiNumber("flex", 1.0).toFloat())
                        flexTotal += flex
                        if (flex > 0f) unit = max(unit, heights[idx] / flex)
                    }
                }
                fixedSum + unit * flexTotal
            } else {
                heights.sum()
            }
            inset * 2f + content + childGap * max(0, node.children.size - 1)
        }
    }
}

private fun layoutMock(
    node: MockNode,
    x: Float,
    y: Float,
    width: Float,
    height: Float,
    autoHeight: Boolean,
    rects: MutableList<MockRect>,
    labels: MutableList<MockLabel>,
) {
    val p = node.props
    val childGap = p.genuiNumber("gap", 1.0).toFloat()
    val inset = p.genuiNumber("pad", 1.0).toFloat()

    when (node.dir) {
        MockDir.Col, MockDir.Row -> {
            val kids = node.children
            if (kids.isEmpty()) return
            val innerX = x + inset
            val innerY = y + inset
            val innerW = max(0f, width - inset * 2f)
            val innerH = max(0f, height - inset * 2f)
            val isCol = node.dir == MockDir.Col
            val inner = if (isCol) innerH else innerW
            val available = max(0f, inner - childGap * max(0, kids.size - 1))
            val mainKey = if (isCol) "h" else "w"
            val totalFixed = kids.sumOf { max(0.0, it.props.genuiNumber(mainKey, 0.0)) }.toFloat()
            val intrinsicWeights = autoHeight && isCol && kids.none {
                it.props.genuiNumber("h", 0.0) <= 0.0 && it.props["flex"] is GenuiValue.Number
            }
            fun weightOf(child: MockNode): Float {
                if (child.props.genuiNumber(mainKey, 0.0) > 0.0) return 0f
                if (intrinsicWeights) return measureMockHeight(child)
                return max(0f, child.props.genuiNumber("flex", 1.0).toFloat())
            }
            val flexSum = kids.sumOf { weightOf(it).toDouble() }.toFloat()
            val normalizeFixed = (kids.size > 1 && flexSum == 0f && totalFixed > 0f) || totalFixed > available
            val free = max(0f, available - totalFixed)
            var cursor = if (isCol) innerY else innerX
            for (child in kids) {
                val fixed = max(0f, child.props.genuiNumber(mainKey, 0.0).toFloat())
                val share = when {
                    normalizeFixed -> if (totalFixed > 0f) available * (fixed / totalFixed) else 0f
                    fixed > 0f -> fixed
                    else -> free * (weightOf(child) / max(1f, flexSum))
                }
                if (isCol) {
                    layoutMock(child, innerX, cursor, innerW, share, autoHeight, rects, labels)
                } else {
                    layoutMock(child, cursor, innerY, share, innerH, autoHeight, rects, labels)
                }
                cursor += share + childGap
            }
        }
        MockDir.Lines -> {
            val defaultCount = floor((height + 6f) / 16f).toDouble()
            val count = max(1, p.genuiNumber("count", defaultCount).toInt())
            val lp = p.genuiNumber("pad", 6.0).toFloat()
            val bar = p.genuiNumber("size", 7.0).toFloat()
            val gap = if (count > 1) min(10f, (height - lp * 2f - bar) / (count - 1) - bar) else 0f
            val lastShort = p.genuiBool("lastShort", default = true)
            var ly = y + lp
            for (i in 0 until count) {
                val full = max(8f, width - lp * 2f)
                val w = if (i == count - 1 && lastShort) full * 0.62f else full
                rects.add(MockRect(x + lp, ly, w, bar, "soft", min(3f, bar / 2f)))
                ly += bar + gap
            }
        }
        MockDir.Cell -> {
            val clipIndex = rects.size
            rects.add(MockRect(x, y, width, height, p.genuiOptionalString("tone") ?: "mid", min(4f, min(width / 2f, height / 2f))))
            val text = p.genuiOptionalString("label").orEmpty()
            if (text.isNotEmpty()) {
                val size = if (height >= 26f) 10f else 8f
                labels.add(MockLabel(x + width / 2f, y + height / 2f + size * 0.35f, size, 500, text, clipIndex))
            }
        }
        MockDir.Box -> {
            val clipIndex = rects.size
            rects.add(MockRect(x, y, width, height, p.genuiOptionalString("tone") ?: "mid", min(4f, min(width / 2f, height / 2f))))
            val label = p.genuiOptionalString("label").orEmpty()
            val sub = p.genuiOptionalString("sub").orEmpty()
            val hint = p.genuiOptionalString("hint").orEmpty()
            if (label.isEmpty() && sub.isEmpty() && hint.isEmpty()) return
            val room = max(0f, height - 6f)
            val fs = when {
                room >= 30f -> 12f
                room >= 18f -> 10f
                else -> 8f
            }
            data class Line(val text: String, val size: Float, val weight: Int, val need: Float)
            val want = ArrayList<Line>(3)
            if (label.isNotEmpty()) want.add(Line(label, fs, 600, fs * 1.7f))
            if (sub.isNotEmpty()) want.add(Line(sub, 9f, 400, 15f))
            if (hint.isNotEmpty()) want.add(Line(hint, 8f, 400, 13f))
            var used = 0f
            val visible = ArrayList<Line>(3)
            for (line in want) {
                used += line.need
                if (used <= room) visible.add(line)
            }
            val slots = visible.map { it.size * 1.4f }
            val blockH = slots.sum()
            var ty = y + height / 2f - blockH / 2f
            visible.forEachIndexed { idx, line ->
                val baseline = round((ty + slots[idx] / 2f + line.size * 0.35f) * 10f) / 10f
                labels.add(MockLabel(x + width / 2f, baseline, line.size, line.weight, line.text, clipIndex))
                ty += slots[idx]
            }
        }
    }
}

private fun mockTone(tone: String): Pair<Float, Boolean> = when (tone) {
    "deep" -> 0.50f to false
    "mid" -> 0.30f to false
    "band" -> 0.16f to false
    "soft" -> 0.09f to false
    "faint" -> 0.05f to true
    else -> 0.30f to false
}
