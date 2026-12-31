package app.lody.android.auth

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.os.SystemClock
import android.view.MotionEvent
import android.view.SurfaceHolder
import app.lody.android.R
import app.lody.android.designsystem.lodyAnimationsEnabled
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The sign-in page's jellyfish, set in characters, in step with iOS `LoginJellyfishView`. It builds
 * itself once, when the page first has the window's focus, then swims. The field pass runs one
 * fragment per character cell; the second pass sets whole-pixel characters from it, so they stay
 * sharp. A SurfaceView ignores Compose alpha, so the page covers it while it folds away. Decoration
 * only: without GL it is the plain page, and with animations off it draws one still frame.
 *
 * [entrance] is false once it has played; [onEntrance] reports that the view has started.
 */
@SuppressLint("ViewConstructor")
internal class LoginJellyfishView(context: Context, entrance: Boolean, private val onEntrance: () -> Unit) : GLSurfaceView(context) {
    /** ARGB. */
    data class Palette(val page: Int, val ink: Int, val tentacle: Int, val tip: Int)

    private val animates = lodyAnimationsEnabled()
    private val renderer = JellyfishRenderer(
        context.resources.displayMetrics.density, context.resources.getFont(R.font.lody_jetbrainsmono_bold), still = !animates, built = !animates || !entrance,
    )
    private var interactive = true

    init {
        setEGLContextClientVersion(2)
        setRenderer(renderer)
        renderMode = RENDERMODE_WHEN_DIRTY
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    fun setPalette(palette: Palette) {
        if (renderer.palette == palette) return
        renderer.palette = palette
        if (renderMode == RENDERMODE_WHEN_DIRTY) requestRender()
    }

    /**
     * Pauses continuous GL rendering during fold/unfold transitions so GLThread never competes
     * with RenderThread for buffer swaps while Compose animates the fold mask and sliding panel.
     */
    fun setAnimating(active: Boolean) {
        interactive = active
        val next = if (active && animates) RENDERMODE_CONTINUOUSLY else RENDERMODE_WHEN_DIRTY
        if (renderMode == next) return
        renderMode = next
        requestRender()
    }

    /** Leaving for the email form skips the rest of the entrance. */
    fun skipEntrance() { renderer.skipEntrance = true }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (hasWindowFocus()) start()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        super.surfaceCreated(holder)
        // In split screen the other app can keep the focus.
        postDelayed(::start, FOCUS_WAIT_MS)
    }

    /** At launch the first frames would play behind the system's splash screen, which leaves with the focus change. */
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) start()
    }

    private fun start() {
        if (renderer.started) return
        renderer.started = true
        onEntrance()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!interactive) return false
        renderer.targetX = event.x / max(width, 1)
        renderer.targetY = 1f - event.y / max(height, 1)
        return true
    }

    /** What the entrance needs while it plays. */
    private class Entrance(val build: LoginJellyfishBuild, val frames: LoginJellyfishFrames, val readback: ByteBuffer)

    /** A linked program and its uniforms' locations. */
    private class Program(val id: Int, names: List<String>) {
        val position = GLES20.glGetAttribLocation(id, "p")
        private val uniforms = names.associateWith { GLES20.glGetUniformLocation(id, it) }
        operator fun get(name: String) = uniforms.getValue(name)
    }

    private class JellyfishRenderer(
        private val density: Float, private val font: Typeface, private val still: Boolean, private var built: Boolean,
    ) : Renderer {
        @Volatile var palette = Palette(Color.WHITE, Color.BLACK, Color.BLACK, Color.BLACK)
        @Volatile var targetX = 0.5f
        @Volatile var targetY = 0.5f
        @Volatile var started = false
        @Volatile var skipEntrance = false
        private var pointerX = 0.5f
        private var pointerY = 0.5f
        private var field: Program? = null
        private var glyphs: Program? = null
        /** Whole pixels, so every character is the same size. */
        private val cell = max(2, (CELL_DP * density).roundToInt()).toFloat()
        private var framebuffer = 0
        private val textures = IntArray(4)
        private var columns = 0
        private var rows = 0
        private var width = 1
        private var height = 1
        private var lastFrame = -1L
        private var elapsed = 0.0
        /** The entrance, until it has played. */
        private var entrance: Entrance? = null
        private val triangle: FloatBuffer = ByteBuffer.allocateDirect(6 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            .apply { put(floatArrayOf(-1f, -1f, 3f, -1f, -1f, 3f)); position(0) }

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            field = program(LoginJellyfishShader.FIELD, listOf("t", "r", "m"))
            glyphs = program(LoginJellyfishShader.GLYPHS, SAMPLERS + listOf("size", "grid", "cell", "time", "age", "building", "page", "ink", "tentacle", "tip"))
            glyphs?.let {
                GLES20.glUseProgram(it.id)
                SAMPLERS.forEachIndexed { unit, name -> GLES20.glUniform1i(it[name], unit) }
            }
            val ids = IntArray(1)
            GLES20.glGenFramebuffers(1, ids, 0); framebuffer = ids[0]
            GLES20.glGenTextures(textures.size, textures, 0)
            for (unit in textures.indices) {
                bind(unit)
                val filter = if (unit == ATLAS) GLES20.GL_LINEAR else GLES20.GL_NEAREST
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, filter)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, filter)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            }
            val atlas = atlas()
            bind(ATLAS)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, atlas, 0)
            atlas.recycle()
            columns = 0; rows = 0
            // A new context has lost the entrance's textures.
            if (entrance != null) finishBuild()
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            this.width = max(1, width); this.height = max(1, height)
            val nextColumns = max(1, floor(width / cell).toInt())
            val nextRows = max(1, floor(height / cell).toInt())
            if (nextColumns == columns && nextRows == rows) return
            columns = nextColumns; rows = nextRows
            // Window insets can arrive just after the entrance began; it starts over on the new grid.
            if (entrance != null) { dropEntrance(); elapsed = 0.0 }
            bind(FIELD)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, columns, rows, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffer)
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, textures[FIELD], 0)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        }

        override fun onDrawFrame(gl: GL10?) {
            val palette = palette
            val field = field
            val glyphs = glyphs
            if (skipEntrance && !built) finishBuild()
            val now = SystemClock.uptimeMillis()
            if (field == null || glyphs == null || (!built && !started)) {
                GLES20.glClearColor(Color.red(palette.page) / 255f, Color.green(palette.page) / 255f, Color.blue(palette.page) / 255f, 1f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                return
            }
            if (lastFrame >= 0) elapsed += min(now - lastFrame, 100L) / 1000.0
            lastFrame = now
            pointerX += (targetX - pointerX) * 0.05f
            pointerY += (targetY - pointerY) * 0.05f
            if (!built) {
                if (elapsed >= LoginJellyfishBuild.DURATION) finishBuild()
                else if (entrance == null) startBuild()
            }
            // Bursts hold the pose for a few frames at a time.
            val holds = entrance != null && LoginJellyfishBuild.force(elapsed) > 0
            // A page that never moves rests on a stretched-out pose.
            val clock = if (still) 1.8 else elapsed
            val pose = (if (holds) floor(clock * 14) / 14 else clock) + 3

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffer)
            GLES20.glViewport(0, 0, columns, rows)
            GLES20.glUseProgram(field.id)
            GLES20.glUniform1f(field["t"], pose.toFloat())
            GLES20.glUniform2f(field["r"], columns.toFloat(), rows.toFloat())
            GLES20.glUniform2f(field["m"], pointerX, pointerY)
            drawTriangle(field)
            // The frames look for the body in this very pose, so read it back before drawing.
            entrance?.takeIf { it.build.needsAdvance(elapsed) }?.let { advance(it, pose, palette) }

            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            GLES20.glViewport(0, 0, width, height)
            GLES20.glUseProgram(glyphs.id)
            GLES20.glUniform2f(glyphs["size"], width.toFloat(), height.toFloat())
            GLES20.glUniform2f(glyphs["grid"], columns.toFloat(), rows.toFloat())
            GLES20.glUniform1f(glyphs["cell"], cell)
            GLES20.glUniform1f(glyphs["time"], pose.toFloat())
            GLES20.glUniform1f(glyphs["age"], elapsed.toFloat())
            GLES20.glUniform1f(glyphs["building"], if (entrance == null) 0f else 1f)
            setColor(glyphs["page"], palette.page)
            setColor(glyphs["ink"], palette.ink)
            setColor(glyphs["tentacle"], palette.tentacle)
            setColor(glyphs["tip"], palette.tip)
            drawTriangle(glyphs)
        }

        private fun startBuild() {
            val frames = LoginJellyfishFrames(columns, rows, cell, density, font)
            bind(FRAMES)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, frames.bitmap, 0)
            entrance = Entrance(LoginJellyfishBuild(columns, rows), frames, ByteBuffer.allocateDirect(columns * rows * 4))
        }

        private fun advance(entrance: Entrance, pose: Double, palette: Palette) {
            val build = entrance.build
            val frames = entrance.frames
            GLES20.glReadPixels(0, 0, columns, rows, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, entrance.readback)
            build.advance(elapsed, pose, entrance.readback)
            bind(MARKS)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, columns, rows, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, build.marks)
            frames.draw(build, palette.page, palette.ink)
            bind(FRAMES)
            GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, frames.bitmap)
        }

        private fun finishBuild() {
            built = true
            dropEntrance()
        }

        private fun dropEntrance() {
            val frames = entrance?.frames ?: return
            entrance = null
            frames.bitmap.recycle()
            // Gives back the page-sized texture.
            bind(FRAMES)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, 1, 1, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        }

        /** The characters side by side, white on black, each centred in a square of two cells. */
        private fun atlas(): Bitmap {
            val side = cell * 2
            val characters = LoginJellyfishShader.CHARACTERS
            val bitmap = Bitmap.createBitmap((side * characters.length).toInt(), side.toInt(), Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap).apply { drawColor(Color.BLACK) }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                typeface = font
                textSize = side * 0.96f
                textAlign = Paint.Align.CENTER
            }
            val baseline = side / 2 - (paint.ascent() + paint.descent()) / 2
            characters.forEachIndexed { index, character -> canvas.drawText(character.toString(), (index + 0.5f) * side, baseline, paint) }
            return bitmap
        }

        private fun bind(unit: Int) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[unit])
        }

        private fun setColor(location: Int, color: Int) =
            GLES20.glUniform3f(location, Color.red(color) / 255f, Color.green(color) / 255f, Color.blue(color) / 255f)

        private fun drawTriangle(program: Program) {
            GLES20.glEnableVertexAttribArray(program.position)
            GLES20.glVertexAttribPointer(program.position, 2, GLES20.GL_FLOAT, false, 0, triangle)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3)
        }

        private fun program(fragment: String, uniforms: List<String>): Program? {
            fun compile(type: Int, source: String): Int {
                val shader = GLES20.glCreateShader(type)
                GLES20.glShaderSource(shader, source)
                GLES20.glCompileShader(shader)
                val status = IntArray(1)
                GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
                return if (status[0] == 0) 0 else shader
            }
            val vertexShader = compile(GLES20.GL_VERTEX_SHADER, LoginJellyfishShader.VERTEX)
            val fragmentShader = compile(GLES20.GL_FRAGMENT_SHADER, fragment)
            if (vertexShader == 0 || fragmentShader == 0) return null
            val program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, vertexShader)
            GLES20.glAttachShader(program, fragmentShader)
            GLES20.glLinkProgram(program)
            val status = IntArray(1)
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
            return if (status[0] == 0) null else Program(program, uniforms)
        }
    }

    private companion object {
        /** dp per character. */
        const val CELL_DP = 5f
        const val FOCUS_WAIT_MS = 1500L
        // Texture units, in the order of SAMPLERS.
        const val FIELD = 0
        const val ATLAS = 1
        const val MARKS = 2
        const val FRAMES = 3
        val SAMPLERS = listOf("field", "atlas", "marks", "frames")
    }
}
