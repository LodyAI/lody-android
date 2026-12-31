package app.lody.android.auth

import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LoginJellyfishBuildTest {
    /** A body in the middle of the grid, crown at the top. */
    private fun field(columns: Int, rows: Int): ByteBuffer = ByteBuffer.allocateDirect(columns * rows * 4).also { field ->
        for (row in 10 until rows - 10) for (column in 15 until columns - 15) {
            val cell = (row * columns + column) * 4
            field.put(cell + 2, 255.toByte())
            field.put(cell + 3, (20 + 200 * row / rows).toByte())
        }
    }

    @Test fun uncoversTheWholeBodyAndLeavesNoFrames() {
        val columns = 82; val rows = 76
        val field = field(columns, rows)
        val build = LoginJellyfishBuild(columns, rows)
        val names = mutableSetOf<String>()
        var step = 0
        while (step / 60.0 < 0.8) {
            val now = step++ / 60.0
            if (build.needsAdvance(now)) build.advance(now, pose = now + 3, field = field)
            build.frames.forEach { frame -> frame.agent?.let { names += it.name } }
            // A cell uncovered this tick shows this tick.
            val times = (0 until columns * rows).map { build.marks.get(it * 4).toInt() and 0xff }.filter { it != 255 }
            if (now < 0.6) assertTrue(times.all { it / 200.0 <= build.time })
        }
        build.advance(0.85, pose = 3.85, field = field)

        assertEquals(setOf("Codex", "Claude Code", "Grok"), names)
        assertTrue(build.frames.isEmpty())
        for (cell in 0 until columns * rows) {
            if (field.get(cell * 4 + 2).toInt() != 0) assertTrue(build.marks.get(cell * 4).toInt() and 0xff != 255)
        }
    }
}
