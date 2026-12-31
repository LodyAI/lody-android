package app.lody.android.auth

import java.nio.ByteBuffer
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The sign-in jellyfish's entrance, step for step iOS `LoginJellyfishBuild`. Detection frames sweep
 * from the crown to the tentacles and uncover the cells they close around; everything holds for a
 * tick and cuts, nothing eases. All positions are in character cells, from the top-left.
 */
internal class LoginJellyfishBuild(private val columns: Int, private val rows: Int) {
    class Frame(
        var x: Int, var y: Int, val width: Int, val height: Int,
        val end: Double,
        /** 0 plain, 1 solid blue, 2 scrambled, 3 double-size characters. */
        val treatment: Int,
        /** Dotted back to the frame before it. */
        val linked: Boolean,
        val agent: Agent? = null,
    )

    /** A named frame that stays on one point of the body. */
    class Agent(val name: String, val x: Double, val y: Double, val size: Int, val start: Double, val end: Double)

    private class Burst(val start: Double, val end: Double, val force: Double)

    val frames = mutableListOf<Frame>()
    /** Per cell, as `LoginJellyfishShader.GLYPHS` reads them. */
    val marks: ByteBuffer = ByteBuffer.allocateDirect(columns * rows * 4)
    var time = 0.0
        private set
    /** Sideways shift of each row, in cells. */
    private val shift = IntArray(rows)
    private var lastTick = -1
    private val uncovered = DoubleArray(columns * rows) { HIDDEN }
    private val hit = BooleanArray(columns * rows)
    /** Distance down the body. */
    private val down = DoubleArray(columns * rows)
    private val waiting = ArrayDeque(
        listOf(
            Agent("Codex", x = -0.15, y = 0.62, size = 8, start = 0.04, end = 0.72),
            Agent("Claude Code", x = 0.05, y = -0.45, size = 7, start = 0.18, end = 0.75),
            Agent("Grok", x = 0.2, y = -1.95, size = 6, start = 0.34, end = 0.79),
        ),
    )
    /** Seeded, so every sign-in page builds the same way. */
    private var seed = 0x9E3779B97F4A7C15uL.toLong()

    fun needsAdvance(at: Double) = (at / TICK).toInt() != lastTick

    /** [field] is the field pass read back for the pose at [pose]. */
    fun advance(now: Double, pose: Double, field: ByteBuffer) {
        lastTick = (now / TICK).toInt()
        time = now
        for (cell in hit.indices) {
            hit[cell] = field.get(cell * 4 + 2).toInt() and 0xff > 127
            down[cell] = (field.get(cell * 4 + 3).toInt() and 0xff) / 255.0 * 5 - 1.5
        }
        frames.removeAll { it.end <= now }
        if (lastTick % 2 == 0) slice(force(now))

        val body = hit.indices.filter { hit[it] }
        val missing = body.filter { uncovered[it] == HIDDEN }
        if (now < SWEEP) {
            val front = -0.9 + 3.7 * now / (SWEEP * 0.88)
            repeat(if (lastTick < 2) 1 else 2 + lastTick % 2) {
                val frame = detect(if (missing.isEmpty() || roll() > 0.92) body else missing, front) ?: return@repeat
                frames += frame
                uncover(frame)
            }
        }
        while (waiting.isNotEmpty() && waiting.first().start <= now) {
            val agent = waiting.removeFirst()
            frames += Frame(0, 0, agent.size, agent.size, agent.end, treatment = 0, linked = true, agent = agent)
        }
        for (frame in frames) {
            val agent = frame.agent ?: continue
            val (x, y) = place(agent, pose)
            frame.x = x.toInt() - agent.size / 2
            frame.y = y.toInt() - agent.size / 2
            uncover(frame)
        }
        if (now >= SWEEP) for (cell in missing) if (uncovered[cell] == HIDDEN) uncovered[cell] = now + roll() * 0.05
        mark()
    }

    fun shiftOf(frame: Frame) = shift[(frame.y + frame.height / 2).coerceIn(0, rows - 1)]

    /** Cuts the body into bands and pushes some of them sideways. */
    private fun slice(force: Double) {
        shift.fill(0)
        var row = 0
        while (row < rows) {
            val end = min(rows, row + 3 + (roll() * 9).toInt())
            if (roll() < 0.5 * force) shift.fill(((roll() - 0.5) * 26 * force).toInt(), row, end)
            row = end
        }
    }

    private fun detect(cells: List<Int>, front: Double): Frame? {
        if (cells.isEmpty()) return null
        // Of a few candidates, take the one nearest the sweep's front.
        var pick = cells[0]
        var best = Double.POSITIVE_INFINITY
        repeat(10) {
            val cell = cells[(roll() * cells.size).toInt()]
            val ahead = down[cell] - front
            val score = (if (ahead > 0) ahead * 2 else ahead * -0.45) + roll() * 0.35
            if (score < best) { best = score; pick = cell }
        }
        val width = WIDTHS[(roll() * WIDTHS.size).toInt()] + if (front > 0.6) 2 else 0
        val height = max(3, width - (roll() * 3).toInt())
        val left = max(0, pick % columns - width / 2)
        val top = max(0, pick / columns - height / 2)
        // Close the frame around the body it found.
        var x0 = columns; var x1 = 0; var y0 = rows; var y1 = 0
        for (row in top until min(rows, top + height)) for (column in left until min(columns, left + width)) {
            if (!hit[row * columns + column]) continue
            x0 = min(x0, column); x1 = max(x1, column + 1)
            y0 = min(y0, row); y1 = row + 1
        }
        if (x1 - x0 <= 1 || y1 - y0 <= 1) return null
        val kind = roll()
        val treatment = when { kind < 0.22 -> 1; kind < 0.34 -> 2; kind < 0.39 -> 3; else -> 0 }
        return Frame(x0, y0, x1 - x0, y1 - y0, end = time + 0.06 + 0.07 * roll(), treatment = treatment, linked = roll() < 0.6)
    }

    private fun uncover(frame: Frame) = forEachCell(frame, 0) { if (uncovered[it] == HIDDEN) uncovered[it] = time }

    private fun mark() {
        for (cell in uncovered.indices) {
            // Rounded down, or a cell uncovered now would wait for the next frame.
            val at = if (uncovered[cell] == HIDDEN) 255 else min(254, (uncovered[cell] * 200).toInt())
            marks.put(cell * 4, at.toByte())
            marks.put(cell * 4 + 1, (shift[cell / columns] + 128).toByte())
            marks.put(cell * 4 + 2, 0)
        }
        // A frame and what it holds move together.
        for (frame in frames) {
            val offset = shiftOf(frame)
            forEachCell(frame, offset) {
                marks.put(it * 4 + 1, (offset + 128).toByte())
                if (frame.treatment > 0) marks.put(it * 4 + 2, frame.treatment.toByte())
            }
        }
    }

    private inline fun forEachCell(frame: Frame, offset: Int, body: (Int) -> Unit) {
        for (row in max(0, frame.y) until min(rows, frame.y + frame.height)) {
            for (column in max(0, frame.x + offset) until min(columns, frame.x + offset + frame.width)) body(row * columns + column)
        }
    }

    /** Where a point of the body is drawn: the shader's `swim` and tail bend, undone. */
    private fun place(agent: Agent, t: Double): Pair<Double, Double> {
        val phase = (t - 0.35) / 2.6 % 1
        val tail = max(0.0, -agent.y)
        val x = agent.x + (0.07 + 0.03 * sin(t * 1.2 - tail)) * tail * tail
        val y = agent.y + 0.16 * smooth(0.0, 0.3, phase) * (1 - smooth(0.3, 1.0, phase))
        val angle = 0.72 + 0.05 * sin(t * 0.6)
        val scale = 1.7 / 7.4 / 1.24 * rows
        return Pair(
            columns / 2.0 + (cos(angle) * x - sin(angle) * y - 0.6) * scale,
            rows / 2.0 - (sin(angle) * x + cos(angle) * y - 0.2 + 0.95) * scale,
        )
    }

    private fun smooth(from: Double, to: Double, value: Double): Double {
        val k = ((value - from) / (to - from)).coerceIn(0.0, 1.0)
        return k * k * (3 - 2 * k)
    }

    private fun roll(): Double {
        seed = seed * 6_364_136_223_846_793_005L + 1_442_695_040_888_963_407L
        return (seed ushr 33).toDouble() / (1L shl 31)
    }

    companion object {
        /** The frames are gone by 0.8 s; the last faint dots behind the body arrive by 1 s. */
        const val DURATION = 1.0
        const val TICK = 1.0 / 30
        /** Frames have reached the tips by now; the few cells they missed fill in. */
        private const val SWEEP = 0.67
        private const val HIDDEN = 1e5
        private val WIDTHS = intArrayOf(4, 5, 7, 8, 10)
        /** Each burst of slicing is weaker than the first, so the body settles. */
        private val BURSTS = listOf(
            Burst(0.08, 0.19, 0.6), Burst(0.25, 0.35, 0.54), Burst(0.42, 0.54, 0.6), Burst(0.62, 0.68, 0.42), Burst(0.78, 0.81, 0.24),
        )

        fun force(at: Double) = BURSTS.firstOrNull { at >= it.start && at < it.end }?.force ?: 0.0
    }
}
