package app.lody.android.designsystem

import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

internal enum class JellyfishPart { Bell, Core, Tentacle, OralArm }

internal data class JellyfishPoint(
    val x: Float,
    val y: Float,
    val z: Float,
    val part: JellyfishPart,
    val param: Float,
    val angle: Float,
)

internal data class CompactBellPose(
    val centerX: Float,
    val rimY: Float,
    val apexY: Float,
    val halfWidth: Float,
    val rimWave: Float,
)

/**
 * Pure geometry and kinematics ported from `lody.ai/home/` (`UnderwaterPointCloudBackground`):
 * website-proportioned bell profile, scalloped 11-lobe rim, inner glowing core, 5 ruffled
 * multi-strand oral arms, 16 long trailing tentacles, and a traveling contraction wave.
 */
internal object JellyfishLoadingModel {
    const val POINT_CLOUD_MIN_DP = 24f
    const val FRAME_INTERVAL_MS = 16L
    const val PULSE_SPEED = 2.6f
    const val WAVE_LEN = 2.6f
    const val SWAY_SPEED = 2.1f
    const val REST_TIME_SECONDS = 0.45
    const val BELL_LOBES = 11
    const val RIM_SCALLOP = 0.07f
    const val STRIDE = 4
    const val COMPACT_TENTACLE_COUNT = 3
    const val COMPACT_TENTACLE_SEGMENTS = 6
    const val COMPACT_TENTACLE_VERTICES = COMPACT_TENTACLE_SEGMENTS + 1
    const val COMPACT_HOP_LIFT = 0.149f
    const val POINT_CLOUD_HOP_LIFT = 0.72f
    // The body settles so the bell rim sits just past the box mid-line on the first frame and
    // the pulse presses a few dp further at the pill's 30 dp mark: the jellyfish pulses mostly
    // in place instead of bobbing far.
    const val COMPACT_MIDLINE_SETTLE = 0.156f
    const val POINT_CLOUD_MIDLINE_SETTLE = 0.60f
    // Settling the body shortens the silhouette, so the body also narrows to keep the website's
    // slender width/height proportion in the square icon box.
    const val POINT_CLOUD_WIDTH_SCALE = 0.82f
    const val COMPACT_BELL_SEGMENTS = 12
    const val COMPACT_BELL_OUTLINE_POINTS = COMPACT_BELL_SEGMENTS * 2 + 1

    // Batch buckets approximate per-point alpha and Fresnel radius within half a step so one
    // drawPoints call can cover every point sharing a bucket instead of one drawCircle each.
    const val ALPHA_BUCKETS = 8
    const val RADIUS_BUCKETS = 4
    const val RADIUS_MIN = 0.40f
    const val RADIUS_MAX = 1.32f
    const val CORE_BUCKETS = ALPHA_BUCKETS * RADIUS_BUCKETS
    const val HALO_FIRST_ALPHA_BUCKET = ALPHA_BUCKETS / 2

    private const val HALF_PI = (PI / 2.0).toFloat()
    private const val TWO_PI = (PI * 2.0).toFloat()
    private const val CAMERA_TILT_RAD = 0.10f
    private const val CAMERA_Z = 6.5f
    private const val WORLD_Y_CENTER = -0.895f
    private const val WORLD_HALF_SPAN = 2.15f

    private val PART_BELL = JellyfishPart.Bell.ordinal.toByte()
    private val PART_CORE = JellyfishPart.Core.ordinal.toByte()
    private val PART_TENTACLE = JellyfishPart.Tentacle.ordinal.toByte()
    private val PART_ORAL = JellyfishPart.OralArm.ordinal.toByte()

    private val COMPACT_ANCHORS = floatArrayOf(-0.75f, 0f, 0.75f)
    private val COMPACT_LENGTHS = floatArrayOf(0.42f, 0.598f, 0.42f)
    private val COMPACT_PHASES = floatArrayOf(0f, 2.1f, 4.2f)

    init {
        require(COMPACT_ANCHORS.size == COMPACT_TENTACLE_COUNT) { "Compact anchor table out of sync" }
        require(COMPACT_LENGTHS.size == COMPACT_TENTACLE_COUNT) { "Compact length table out of sync" }
        require(COMPACT_PHASES.size == COMPACT_TENTACLE_COUNT) { "Compact phase table out of sync" }
    }

    val pointCloud: List<JellyfishPoint> = buildPointCloud()

    // SoA primitive layout keeps the per-frame projection loop cache-friendly and unboxing-free.
    private val ptX = FloatArray(pointCloud.size) { pointCloud[it].x }
    private val ptY = FloatArray(pointCloud.size) { pointCloud[it].y }
    private val ptZ = FloatArray(pointCloud.size) { pointCloud[it].z }
    private val ptParam = FloatArray(pointCloud.size) { pointCloud[it].param }
    private val ptAngle = FloatArray(pointCloud.size) { pointCloud[it].angle }
    private val ptPart = ByteArray(pointCloud.size) { pointCloud[it].part.ordinal.toByte() }

    // `Modifier.size` rounds dp to whole pixels, so a box requested at exactly this threshold can
    // measure a fraction of a dp under it. Half a dp of slack keeps a 24 dp request on the
    // point-cloud tier on every density.
    fun usePointCloud(minDimensionDp: Float): Boolean =
        minDimensionDp >= POINT_CLOUD_MIN_DP - 0.5f

    fun alphaBucket(alpha: Float): Int =
        (alpha * ALPHA_BUCKETS).toInt().coerceIn(0, ALPHA_BUCKETS - 1)

    fun alphaBucketValue(bucket: Int): Float = (bucket + 0.5f) / ALPHA_BUCKETS

    fun radiusBucket(radiusFactor: Float): Int =
        (((radiusFactor - RADIUS_MIN) / (RADIUS_MAX - RADIUS_MIN)) * RADIUS_BUCKETS)
            .toInt()
            .coerceIn(0, RADIUS_BUCKETS - 1)

    fun radiusBucketValue(bucket: Int): Float =
        RADIUS_MIN + (bucket + 0.5f) * (RADIUS_MAX - RADIUS_MIN) / RADIUS_BUCKETS

    fun coreBucket(alpha: Float, radiusFactor: Float): Int =
        alphaBucket(alpha) * RADIUS_BUCKETS + radiusBucket(radiusFactor)

    fun hash2D(a: Float, b: Float): Float {
        val v = sin(a * 127.1 + b * 311.7) * 43758.5453123
        return (v - floor(v)).toFloat()
    }

    fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    fun bellRadius(t: Float): Float =
        bellProfileRadius(t) * (1f - 0.08f * smoothstep(0.9f, 1f, t))

    /**
     * Bell half-width at [t] (0 apex, 1 rim), shared by both tiers. The `0.7` exponent keeps the
     * dome wide and rounded near the apex instead of tapering to a pointed arch.
     */
    private fun bellProfileRadius(t: Float): Float =
        sin(t * HALF_PI).coerceAtLeast(0f).pow(0.7f)

    fun bellY(t: Float): Float = cos(t * HALF_PI) * 0.72f - max(0f, t - 0.9f) * 0.50f

    fun contractionWave(timeSeconds: Double, along: Float): Float =
        sin(timeSeconds * PULSE_SPEED - along * WAVE_LEN).toFloat()

    /**
     * The point-cloud body hop: the contraction wave squeezes the bell and drives the body down,
     * then relaxing lets it settle back. The hop is shallow so the bell rim stays near the
     * icon's mid-line, pressing a few dp past it at the bottom of the pulse; the contraction
     * still gives the pulse its life. The trailing tentacle tips hold their place, so the
     * visible effect is the bell pressing the curtain flat.
     */
    fun bodyHopY(timeSeconds: Double): Float {
        val c = contractionWave(timeSeconds, 0.9f)
        return -(POINT_CLOUD_MIDLINE_SETTLE + POINT_CLOUD_HOP_LIFT * (0.5f + 0.5f * c))
    }

    private fun buildPointCloud(): List<JellyfishPoint> = buildList {
        add(JellyfishPoint(0f, bellY(0f), 0f, JellyfishPart.Bell, 0f, 0f))

        for (ring in 1..8) {
            val t = ring / 8f
            val s = bellRadius(t)
            val c = bellY(t)
            val ringCount = max(6, (5f + 22f * s).roundToInt())
            val scallop = smoothstep(0.78f, 1f, t)
            for (i in 0 until ringCount) {
                val d = i.toFloat() / ringCount * TWO_PI + ring * 0.55f
                val rMod = s * (1f + RIM_SCALLOP * sin(d * BELL_LOBES) * scallop)
                val yMod = c + cos(d * BELL_LOBES) * 0.03f * scallop
                add(JellyfishPoint(rMod * cos(d), yMod, rMod * sin(d), JellyfishPart.Bell, t, d))
            }
        }

        // A compact knot at the bell's centre. Spread over the dome it used to line up into a
        // bright vertical seam through the bell; a tight cluster reads as the inner glow instead.
        for (i in 0 until 10) {
            val a = i / 10f * TWO_PI
            val r = 0.10f * (0.55f + 0.45f * hash2D(i.toFloat(), 11f))
            val y = 0.30f + (hash2D(i.toFloat(), 13f) - 0.5f) * 0.10f
            add(JellyfishPoint(cos(a) * r, y, sin(a) * r, JellyfishPart.Core, 0.25f, a))
        }

        for (arm in 0 until 5) {
            val angle = arm / 5f * TWO_PI
            val length = 1.45f + (hash2D(arm.toFloat(), 3f) - 0.5f) * 0.35f
            for (step in 1..10) {
                val c = step / 10f
                val radial = 0.12f + 0.25f * sin(c * HALF_PI)
                val halfRibbon = 0.13f * (1f - c)
                val cosAng = cos(angle)
                val sinAng = sin(angle)
                val cosOrtho = cos(angle + HALF_PI)
                val sinOrtho = sin(angle + HALF_PI)
                val ruffle = sin(c * 11f + arm) * 0.05f * (1f - c)
                val y = 0.05f - c * length
                if (step % 2 == 1) {
                    for (strand in intArrayOf(-1, 1)) {
                        val d = strand * halfRibbon + ruffle
                        add(JellyfishPoint(radial * cosAng + d * cosOrtho, y, radial * sinAng + d * sinOrtho, JellyfishPart.OralArm, c, angle))
                    }
                } else {
                    add(JellyfishPoint(radial * cosAng + ruffle * cosOrtho, y, radial * sinAng + ruffle * sinOrtho, JellyfishPart.OralArm, c, angle))
                }
            }
        }

        for (idx in 0 until 16) {
            val angle = idx / 16f * TWO_PI + (hash2D(idx.toFloat(), 7f) - 0.5f) * 0.18f
            val rimR = bellRadius(0.99f) * (0.72f + hash2D(idx.toFloat(), 2f) * 0.12f)
            val baseX = rimR * cos(angle)
            val baseZ = rimR * sin(angle)
            val length = 1.90f + hash2D(idx.toFloat(), 5f) * 0.90f
            for (step in 0 until 15) {
                val s = step / 15f
                if (s > 0.52f && hash2D(idx * 3.1f, step.toFloat()) < s * 0.18f) continue
                add(
                    JellyfishPoint(
                        baseX * (1f - 0.18f * s),
                        -0.05f - s * length,
                        baseZ * (1f - 0.18f * s),
                        JellyfishPart.Tentacle,
                        s,
                        angle,
                    ),
                )
            }
        }
    }

    /**
     * Projects [pointCloud] into normalized `[0, 1]` viewport coordinates and Fresnel / depth
     * modulated dot attributes (`[nx, ny, radiusFactor, alpha]` per point) without allocations.
     */
    fun projectPointCloud(timeSeconds: Double, out: FloatArray) {
        val count = ptPart.size
        require(out.size >= count * STRIDE) { "Projection buffer too small: ${out.size}" }

        val bobY = bodyHopY(timeSeconds)
        val roll = (0.035 * sin(timeSeconds * 0.65)).toFloat()
        val cosRoll = cos(roll)
        val sinRoll = sin(roll)
        val cosTilt = cos(CAMERA_TILT_RAD)
        val sinTilt = sin(CAMERA_TILT_RAD)

        for (i in 0 until count) {
            val part = ptPart[i]
            val param = ptParam[i]
            val angle = ptAngle[i]
            val along = if (part == PART_BELL || part == PART_CORE) param else 1f + param
            val c = contractionWave(timeSeconds, along)
            var px = ptX[i]
            var py = ptY[i]
            var pz = ptZ[i]
            val glow: Float

            when (part) {
                PART_BELL, PART_CORE -> {
                    val k = smoothstep(0.1f, 1.0f, param)
                    val scale = 1f - 0.16f * c * k
                    px *= scale
                    pz *= scale
                    py += 0.14f * c * k * param
                    glow = if (part == PART_CORE) {
                        // A soft inner glow; brighter values read as a bright bead through the bell.
                        0.42f
                    } else {
                        (0.45f + 0.55f * param + smoothstep(0.85f, 1.0f, param) * 0.30f)
                            .coerceAtMost(1f)
                    }
                }

                PART_TENTACLE -> {
                    // Tentacle roots share the rim's contraction factor so they stay fused to the bell rim.
                    val attach = 1f - param
                    val scaleXZ = 1f - 0.16f * c * (0.4f + 0.6f * attach)
                    px *= scaleXZ
                    pz *= scaleXZ
                    py += 0.14f * c * (0.4f + 0.6f * attach)
                    px += sin(timeSeconds * SWAY_SPEED + param * 5.0 + angle * 1.4).toFloat() * 0.22f * param
                    pz += cos(timeSeconds * (SWAY_SPEED * 0.88) + param * 4.0 + angle).toFloat() * 0.18f * param
                    glow = ((1f - param) * 0.52f + 0.28f).coerceIn(0.18f, 0.85f)
                }

                else -> {
                    px += sin(timeSeconds * (SWAY_SPEED * 0.78) + param * 6.0 + angle * 2.0).toFloat() * 0.14f * param
                    pz += cos(timeSeconds * (SWAY_SPEED * 0.7) + param * 5.0 + angle).toFloat() * 0.12f * param
                    py += 0.05f * c * param
                    glow = ((1f - param) * 0.50f + 0.25f).coerceIn(0.18f, 0.82f)
                }
            }

            // The bell leads the hop; tentacle and oral-arm tips trail, so the long parts
            // bunch up under the bell at the top of each bounce instead of moving rigidly.
            val hopWeight = when (part) {
                PART_TENTACLE -> 1f - param
                PART_ORAL -> 1f - 0.60f * param
                else -> 1f
            }
            py += bobY * hopWeight
            val sx = px * POINT_CLOUD_WIDTH_SCALE
            val sz = pz * POINT_CLOUD_WIDTH_SCALE
            val rx = sx * cosRoll - py * sinRoll
            val ry0 = sx * sinRoll + py * cosRoll
            val ry = ry0 * cosTilt - sz * sinTilt
            val rz = ry0 * sinTilt + sz * cosTilt

            val persp = CAMERA_Z / (CAMERA_Z - rz)
            val nx = 0.5f + (rx * persp) / (2f * WORLD_HALF_SPAN)
            val ny = 0.5f - ((ry - WORLD_Y_CENTER) * persp) / (2f * WORLD_HALF_SPAN)

            val frontFactor = ((rz + 1.15f) / 2.3f).coerceIn(0f, 1f)
            val rimFactor = smoothstep(0.78f, 1.0f, param)

            val radiusFactor: Float
            val alpha: Float
            when (part) {
                PART_BELL -> {
                    // Fast sqrt Fresnel limb brightening keeps the upper dome airy while accentuating the 3D contour.
                    val normalY = ry - 0.12f
                    val normalLen = max(0.001f, sqrt(rx * rx + normalY * normalY + rz * rz))
                    val limb = (1f - abs(rz / normalLen)).coerceIn(0f, 1f)
                    val shellShade = max(0.42f + 0.58f * sqrt(limb), rimFactor * 0.96f)
                    val depthShade = 0.42f + 0.58f * frontFactor
                    radiusFactor = (0.72f + 0.42f * frontFactor) * (0.90f + 0.22f * rimFactor)
                    alpha = (glow * shellShade * depthShade).coerceIn(0.08f, 0.96f)
                }

                PART_CORE -> {
                    radiusFactor = 0.85f + 0.25f * frontFactor
                    alpha = (glow * (0.60f + 0.40f * frontFactor)).coerceIn(0.14f, 0.52f)
                }

                PART_ORAL -> {
                    radiusFactor = 0.70f + 0.30f * frontFactor
                    alpha = (glow * (0.48f + 0.52f * frontFactor)).coerceIn(0.12f, 0.80f)
                }

                else -> {
                    radiusFactor = (0.70f + 0.28f * frontFactor) * (1f - 0.30f * param)
                    alpha = (glow * (0.42f + 0.58f * frontFactor)).coerceIn(0.06f, 0.82f)
                }
            }

            val base = i * STRIDE
            out[base] = nx
            out[base + 1] = ny
            out[base + 2] = radiusFactor
            out[base + 3] = alpha
        }
    }

    fun compactBellPose(timeSeconds: Double): CompactBellPose {
        val c = contractionWave(timeSeconds, 0.9f)
        // The squeeze presses the jellyfish down and relaxing lets it settle back, the same motion
        // the point-cloud tier makes. The shallow hop keeps the rim just past the icon's mid-line
        // and presses a few dp deeper at the bottom of the pulse.
        val hop = COMPACT_HOP_LIFT * (0.5f + 0.5f * c)
        return CompactBellPose(
            centerX = 0.5f,
            rimY = 0.325f + COMPACT_MIDLINE_SETTLE + hop - 0.018f * c,
            apexY = 0.145f + COMPACT_MIDLINE_SETTLE + hop - 0.028f * c,
            // Keep the bell's width/height ratio close to the point-cloud cap so one jellyfish
            // reads at every size. Narrower than before because the settled silhouette is shorter.
            halfWidth = 0.19f * (1f - 0.16f * c),
            rimWave = c,
        )
    }

    private fun compactTentacleX(timeSeconds: Double, tentacleIndex: Int, s: Float, bell: CompactBellPose): Float {
        val anchorFrac = COMPACT_ANCHORS[tentacleIndex]
        val phase = COMPACT_PHASES[tentacleIndex]
        val baseX = bell.centerX + anchorFrac * bell.halfWidth
        val sway = (
            sin(timeSeconds * SWAY_SPEED + s * 4.8 + phase) * 0.075 +
                sin(timeSeconds * (SWAY_SPEED * 0.7) - s * 2.2 + phase) * 0.022
            ).toFloat() * s
        return (baseX + (bell.centerX - baseX) * 0.16f * s + sway).coerceIn(0.06f, 0.94f)
    }

    private fun compactTentacleY(timeSeconds: Double, tentacleIndex: Int, s: Float, bell: CompactBellPose): Float {
        val length = COMPACT_LENGTHS[tentacleIndex]
        val c = contractionWave(timeSeconds, 1f + s)
        // The bell leads the hop; the tip trails so the curtain compresses as the bell presses down.
        val bodyHop = COMPACT_HOP_LIFT * (0.5f + 0.5f * contractionWave(timeSeconds, 0.9f))
        // The settled bell keeps the curtain's reach below the box centre, so the tentacle span
        // shrinks by the same settle and the tips stay where they were.
        return (bell.rimY - bodyHop * s + s * (length - COMPACT_MIDLINE_SETTLE) + 0.012f * c * s)
            .coerceIn(0.06f, 0.955f)
    }

    fun compactTentaclePoint(
        timeSeconds: Double,
        tentacleIndex: Int,
        s: Float,
        bell: CompactBellPose,
    ): Pair<Float, Float> =
        compactTentacleX(timeSeconds, tentacleIndex, s, bell) to compactTentacleY(timeSeconds, tentacleIndex, s, bell)

    /** Writes all [COMPACT_TENTACLE_VERTICES] `(x, y)` joints for one compact tentacle without boxing. */
    fun fillCompactTentacle(
        timeSeconds: Double,
        tentacleIndex: Int,
        bell: CompactBellPose,
        out: FloatArray,
    ) {
        require(out.size >= COMPACT_TENTACLE_VERTICES * 2) { "Compact tentacle buffer too small: ${out.size}" }
        for (seg in 0..COMPACT_TENTACLE_SEGMENTS) {
            val s = seg.toFloat() / COMPACT_TENTACLE_SEGMENTS
            val idx = seg * 2
            out[idx] = compactTentacleX(timeSeconds, tentacleIndex, s, bell)
            out[idx + 1] = compactTentacleY(timeSeconds, tentacleIndex, s, bell)
        }
    }

    /**
     * Writes the compact bell dome as [COMPACT_BELL_OUTLINE_POINTS] `(x, y)` vertices, left rim →
     * apex → right rim. It samples the point cloud's own [bellRadius] / [bellY] profile, including
     * the slight inward tuck at the rim, so both tiers draw the same silhouette.
     */
    fun fillCompactBellOutline(bell: CompactBellPose, out: FloatArray) {
        require(out.size >= COMPACT_BELL_OUTLINE_POINTS * 2) { "Compact bell buffer too small: ${out.size}" }
        val spanY = bell.rimY - bell.apexY
        var slot = 0
        for (step in COMPACT_BELL_SEGMENTS downTo 0) {
            val t = step.toFloat() / COMPACT_BELL_SEGMENTS
            out[slot++] = bell.centerX - bell.halfWidth * bellRadius(t)
            out[slot++] = bell.apexY + spanY * (1f - cos(t * HALF_PI))
        }
        for (step in 1..COMPACT_BELL_SEGMENTS) {
            val t = step.toFloat() / COMPACT_BELL_SEGMENTS
            out[slot++] = bell.centerX + bell.halfWidth * bellRadius(t)
            out[slot++] = bell.apexY + spanY * (1f - cos(t * HALF_PI))
        }
    }
}

private class JellyfishDrawCache {
    var projected: FloatArray? = null
    var pointCoords: FloatArray? = null
    val bucketCounts = IntArray(JellyfishLoadingModel.CORE_BUCKETS)
    val bucketCursors = IntArray(JellyfishLoadingModel.CORE_BUCKETS)
    val bucketOffsets = IntArray(JellyfishLoadingModel.CORE_BUCKETS + 1)
    val pointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    val addXfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
    val compactCoords = FloatArray(JellyfishLoadingModel.COMPACT_TENTACLE_VERTICES * 2)
    val bellOutline = FloatArray(JellyfishLoadingModel.COMPACT_BELL_OUTLINE_POINTS * 2)
    val bellPath = Path()
    val domePath = Path()
    val frontRimPath = Path()
    val backRimPath = Path()
    var strokeWidthPx = -1f
    var bellStroke: Stroke? = null
    var backRimStroke: Stroke? = null
}

// The dark-mode white lift and the per-bucket dot colors, resolved once per (color, theme) so the
// draw loop only indexes instead of converting a Color per bucket per frame.
private const val HIGHLIGHT_THRESHOLD = 0.30f
private const val HIGHLIGHT_SPAN = 0.66f
private const val HIGHLIGHT_STEPS = 15

internal class JellyfishPalette(
    val highlight: Array<Color>?,
    val baseArgb: Int,
    /** One resolved color per [JellyfishLoadingModel.ALPHA_BUCKETS] bucket. */
    val dotArgb: IntArray,
)

/** The white-lift ramp level for [alpha]; levels start at the base color and end near white. */
internal fun highlightIndex(alpha: Float): Int =
    ((alpha - HIGHLIGHT_THRESHOLD) / HIGHLIGHT_SPAN * HIGHLIGHT_STEPS)
        .toInt()
        .coerceIn(0, HIGHLIGHT_STEPS)

internal fun jellyfishPalette(color: Color, isDark: Boolean): JellyfishPalette {
    val highlight = if (isDark && color.luminance() < 0.75f) {
        Array(HIGHLIGHT_STEPS + 1) { idx -> lerp(color, Color.White, (idx / HIGHLIGHT_STEPS.toFloat()) * 0.62f) }
    } else {
        null
    }
    val baseArgb = color.toArgb()
    val dotArgb = IntArray(JellyfishLoadingModel.ALPHA_BUCKETS) { bucket ->
        val alpha = JellyfishLoadingModel.alphaBucketValue(bucket)
        if (highlight != null && alpha > HIGHLIGHT_THRESHOLD) highlight[highlightIndex(alpha)].toArgb() else baseArgb
    }
    return JellyfishPalette(highlight, baseArgb, dotArgb)
}

/**
 * Size-adaptive indeterminate jellyfish loading indicator inspired by `lody.ai/home/`:
 * renders a 2.5D Fresnel-shaded point-cloud jellyfish at large sizes (`>= 24.dp`) and a sculpted
 * translucent vector jellyfish at compact inline sizes (`< 24.dp`), updating strictly in the
 * Compose Draw phase at up to 60 fps without per-frame recompositions or allocations. Point-cloud dots
 * are batched into one `drawPoints` call per quantized alpha/radius bucket.
 */
@Composable
fun LodyJellyfishLoading(
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    // Honour the system animator duration scale (Developer options "Animator duration scale",
    // accessibility "Remove animations"): the jellyfish holds its rest pose when animations are off.
    val context = LocalContext.current
    val animates = remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f
        }.getOrDefault(true)
    }
    // Keep State<Double> un-delegated so reading timeState.value inside Canvas skips Composition.
    val timeState = produceState(JellyfishLoadingModel.REST_TIME_SECONDS, animates) {
        if (!animates) {
            value = JellyfishLoadingModel.REST_TIME_SECONDS
            return@produceState
        }
        var lastFrameMillis = Long.MIN_VALUE
        while (isActive) {
            val frameMillis = withFrameMillis { it }
            // Sample every display frame up to the 60 fps budget; on higher-refresh screens
            // repeat the last sample instead of paying for extra draws.
            if (
                lastFrameMillis == Long.MIN_VALUE ||
                frameMillis - lastFrameMillis >= JellyfishLoadingModel.FRAME_INTERVAL_MS
            ) {
                value = frameMillis / 1000.0
                lastFrameMillis = frameMillis
            }
        }
    }
    val isDark = LodyTheme.colors.bgBase.luminance() < 0.5f
    val palette = remember(color, isDark) { jellyfishPalette(color, isDark) }
    val cache = remember { JellyfishDrawCache() }

    Canvas(
        modifier
            .semantics(mergeDescendants = true) { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }
            .defaultMinSize(minWidth = LodySize.controlLg, minHeight = LodySize.controlLg),
    ) {
        val side = size.minDimension
        if (side <= 0f) return@Canvas
        val ox = (size.width - side) / 2f
        val oy = (size.height - side) / 2f
        val sideDp = side / density
        val timeSeconds = timeState.value

        if (JellyfishLoadingModel.usePointCloud(sideDp)) {
            val count = JellyfishLoadingModel.pointCloud.size
            val projected = cache.projected ?: FloatArray(count * JellyfishLoadingModel.STRIDE).also {
                cache.projected = it
            }
            JellyfishLoadingModel.projectPointCloud(timeSeconds, projected)
            val baseRadius = side * 0.0085f
            val haloAlphaScale = if (isDark) 0.22f else 0.10f
            val coords = cache.pointCoords ?: FloatArray(count * 2).also { cache.pointCoords = it }
            val counts = cache.bucketCounts
            val cursors = cache.bucketCursors
            val offsets = cache.bucketOffsets
            counts.fill(0)

            // Counting sort by (alpha, radius) bucket keeps one reusable coordinate array and
            // lets each bucket render as a single drawPoints call instead of one drawCircle per dot.
            for (i in 0 until count) {
                val base = i * JellyfishLoadingModel.STRIDE
                counts[JellyfishLoadingModel.coreBucket(projected[base + 3], projected[base + 2])]++
            }
            var cursor = 0
            for (bucket in counts.indices) {
                offsets[bucket] = cursor
                cursors[bucket] = cursor
                cursor += counts[bucket]
            }
            offsets[counts.size] = cursor
            for (i in 0 until count) {
                val base = i * JellyfishLoadingModel.STRIDE
                val bucket = JellyfishLoadingModel.coreBucket(projected[base + 3], projected[base + 2])
                val slot = cursors[bucket]
                coords[slot * 2] = ox + projected[base] * side
                coords[slot * 2 + 1] = oy + projected[base + 1] * side
                cursors[bucket] = slot + 1
            }

            drawIntoCanvas { canvas ->
                val native = canvas.nativeCanvas
                val paint = cache.pointPaint
                if (isDark) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        paint.blendMode = android.graphics.BlendMode.PLUS
                    } else {
                        paint.xfermode = cache.addXfermode
                    }
                } else {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) paint.blendMode = null
                    else paint.xfermode = null
                }

                for (alphaBucket in JellyfishLoadingModel.HALO_FIRST_ALPHA_BUCKET until JellyfishLoadingModel.ALPHA_BUCKETS) {
                    val alpha = JellyfishLoadingModel.alphaBucketValue(alphaBucket)
                    paint.color = palette.baseArgb
                    paint.alpha = (alpha * haloAlphaScale * 255f).roundToInt().coerceIn(0, 255)
                    for (radiusBucket in 0 until JellyfishLoadingModel.RADIUS_BUCKETS) {
                        val bucket = alphaBucket * JellyfishLoadingModel.RADIUS_BUCKETS + radiusBucket
                        val pointCount = counts[bucket]
                        if (pointCount == 0) continue
                        paint.strokeWidth = 2f * baseRadius *
                            JellyfishLoadingModel.radiusBucketValue(radiusBucket) * 1.70f
                        native.drawPoints(coords, offsets[bucket] * 2, pointCount * 2, paint)
                    }
                }

                for (alphaBucket in 0 until JellyfishLoadingModel.ALPHA_BUCKETS) {
                    val alpha = JellyfishLoadingModel.alphaBucketValue(alphaBucket)
                    paint.color = palette.dotArgb[alphaBucket]
                    paint.alpha = (alpha * 255f).roundToInt().coerceIn(0, 255)
                    for (radiusBucket in 0 until JellyfishLoadingModel.RADIUS_BUCKETS) {
                        val bucket = alphaBucket * JellyfishLoadingModel.RADIUS_BUCKETS + radiusBucket
                        val pointCount = counts[bucket]
                        if (pointCount == 0) continue
                        paint.strokeWidth = 2f * baseRadius * JellyfishLoadingModel.radiusBucketValue(radiusBucket)
                        native.drawPoints(coords, offsets[bucket] * 2, pointCount * 2, paint)
                    }
                }
            }
        } else {
            // The point cloud lifts its bright dots toward white in dark mode; run the vector
            // tier through the same ramp so one color reads the same at every size.
            fun tint(alpha: Float): Color =
                if (palette.highlight != null && alpha > HIGHLIGHT_THRESHOLD) {
                    palette.highlight[highlightIndex(alpha)]
                } else {
                    color
                }
            val bell = JellyfishLoadingModel.compactBellPose(timeSeconds)
            val centerX = ox + bell.centerX * side
            val halfW = bell.halfWidth * side
            val rimY = oy + bell.rimY * side
            val apexY = oy + bell.apexY * side
            val frontRimCtrlY = rimY + side * 0.028f * (1f + 0.25f * bell.rimWave)
            val backRimCtrlY = rimY - side * 0.020f * (1f + 0.25f * bell.rimWave)

            val outline = cache.bellOutline
            JellyfishLoadingModel.fillCompactBellOutline(bell, outline)
            val leftRimX = ox + outline[0] * side
            val rightRimX = ox + outline[outline.size - 2] * side
            cache.bellPath.apply {
                reset()
                moveTo(leftRimX, rimY)
                var idx = 2
                while (idx < outline.size) {
                    lineTo(ox + outline[idx] * side, oy + outline[idx + 1] * side)
                    idx += 2
                }
                quadraticTo(centerX, frontRimCtrlY, leftRimX, rimY)
                close()
            }
            cache.domePath.apply {
                reset()
                moveTo(leftRimX, rimY)
                var idx = 2
                while (idx < outline.size) {
                    lineTo(ox + outline[idx] * side, oy + outline[idx + 1] * side)
                    idx += 2
                }
            }
            cache.frontRimPath.apply {
                reset()
                moveTo(leftRimX, rimY)
                quadraticTo(centerX, frontRimCtrlY, rightRimX, rimY)
            }
            cache.backRimPath.apply {
                reset()
                moveTo(leftRimX, rimY)
                quadraticTo(centerX, backRimCtrlY, rightRimX, rimY)
            }

            drawPath(cache.bellPath, color = color, alpha = 0.22f)
            drawCircle(
                color = tint(0.38f),
                radius = halfW * 0.22f,
                center = Offset(centerX, apexY + (rimY - apexY) * 0.45f),
                alpha = 0.38f,
            )

            val bellStrokeWidth = (side * 0.072f).coerceAtLeast(0.95.dp.toPx())
            if (cache.strokeWidthPx != bellStrokeWidth || cache.bellStroke == null || cache.backRimStroke == null) {
                cache.strokeWidthPx = bellStrokeWidth
                cache.bellStroke = Stroke(width = bellStrokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
                cache.backRimStroke = Stroke(width = bellStrokeWidth * 0.65f, cap = StrokeCap.Round)
            }
            drawPath(cache.backRimPath, color = tint(0.34f), alpha = 0.34f, style = cache.backRimStroke!!)
            drawPath(cache.domePath, color = tint(0.82f), alpha = 0.82f, style = cache.bellStroke!!)
            drawPath(cache.frontRimPath, color = tint(0.98f), alpha = 0.98f, style = cache.bellStroke!!)

            val coords = cache.compactCoords
            val segments = JellyfishLoadingModel.COMPACT_TENTACLE_SEGMENTS
            for (tentacle in 0 until JellyfishLoadingModel.COMPACT_TENTACLE_COUNT) {
                JellyfishLoadingModel.fillCompactTentacle(timeSeconds, tentacle, bell, coords)
                for (seg in 0 until segments) {
                    val idx = seg * 2
                    val progress = (seg + 0.5f) / segments
                    val strokeW = bellStrokeWidth * (0.84f - 0.28f * progress)
                    val segAlpha = 0.95f - 0.42f * progress
                    drawLine(
                        color = tint(segAlpha),
                        start = Offset(ox + coords[idx] * side, oy + coords[idx + 1] * side),
                        end = Offset(ox + coords[idx + 2] * side, oy + coords[idx + 3] * side),
                        strokeWidth = strokeW,
                        cap = StrokeCap.Round,
                        alpha = segAlpha,
                    )
                }
            }
        }
    }
}
