package app.lody.android.auth

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Draws the entrance's detection frames, their links and agent names on the jellyfish's own grid. */
internal class LoginJellyfishFrames(columns: Int, rows: Int, private val cell: Float, private val density: Float, font: Typeface) {
    val bitmap: Bitmap = Bitmap.createBitmap((columns * cell).toInt(), (rows * cell).toInt(), Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(bitmap)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = font
        textSize = cell * 1.66f
        textAlign = Paint.Align.CENTER
    }

    /** ARGB colours of the page and of the ink on it. */
    fun draw(build: LoginJellyfishBuild, page: Int, ink: Int) {
        bitmap.eraseColor(Color.TRANSPARENT)
        fill.color = ink
        text.color = page
        drawLinks(build)
        for (frame in build.frames) if (frame.agent == null) {
            stroke(0.7f, page, ink) { canvas.drawRect(box(frame, build), line) }
        }
        // Names stay legible above the other frames.
        for (frame in build.frames) {
            val agent = frame.agent ?: continue
            // Cut out for one tick on the way in and out.
            val left = ((frame.end - build.time) / LoginJellyfishBuild.TICK).roundToInt()
            val shown = ((build.time - agent.start) / LoginJellyfishBuild.TICK).toInt()
            if (left == 2 || shown == 1) continue
            val box = box(frame, build)
            stroke(1.4f, page, ink) { drawCorners(box) }
            drawName(agent.name, box)
        }
    }

    private fun box(frame: LoginJellyfishBuild.Frame, build: LoginJellyfishBuild): RectF {
        val x = (frame.x + build.shiftOf(frame)) * cell
        val y = frame.y * cell
        return RectF(x, y, x + frame.width * cell, y + frame.height * cell)
    }

    /** A page-coloured edge under the ink keeps the line readable over the dark crown. */
    private inline fun stroke(width: Float, page: Int, ink: Int, path: () -> Unit) {
        line.color = page; line.strokeWidth = (width + 1.6f) * density; path()
        line.color = ink; line.strokeWidth = width * density; path()
    }

    private fun drawCorners(box: RectF) {
        val arm = cell * 2
        for ((x, across) in listOf(box.left to arm, box.right to -arm)) for ((y, down) in listOf(box.top to arm, box.bottom to -arm)) {
            canvas.drawLine(x + across, y, x, y, line)
            canvas.drawLine(x, y, x, y + down, line)
        }
    }

    private fun drawLinks(build: LoginJellyfishBuild) {
        val half = 0.7f * density
        fill.alpha = 178
        for ((from, to) in build.frames.zipWithNext()) {
            if (!to.linked) continue
            val x = from.x + from.width / 2
            val y = from.y + from.height / 2
            val across = to.x + to.width / 2 - x
            val down = to.y + to.height / 2 - y
            val steps = max(abs(across), abs(down))
            if (steps !in 2..33) continue
            for (step in 0..steps) {
                val dotX = (x + across * step / steps + 0.5f) * cell
                val dotY = (y + down * step / steps + 0.5f) * cell
                canvas.drawRect(dotX - half, dotY - half, dotX + half, dotY + half, fill)
            }
        }
        fill.alpha = 255
    }

    /** Set like the body's dense cells: page on ink, one character per cell. */
    private fun drawName(name: String, box: RectF) {
        val top = box.top - cell * 3
        canvas.drawRect(box.left, top, box.left + (name.length + 1) * cell, top + cell * 2, fill)
        val baseline = top + cell - (text.ascent() + text.descent()) / 2
        name.forEachIndexed { index, character -> canvas.drawText(character.toString(), box.left + (index + 1) * cell, baseline, text) }
    }
}
