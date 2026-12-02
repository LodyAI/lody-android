package app.lody.android.designsystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs

class JellyfishLoadingModelTest {

    @Test
    fun bellRimHoversJustPastTheMidlineThroughTheCycle() {
        val points = JellyfishLoadingModel.pointCloud
        val rim = points.indices.filter {
            points[it].part == JellyfishPart.Bell && points[it].param >= 0.99f
        }
        assertTrue("Bell rim points exist", rim.isNotEmpty())
        val buf = FloatArray(points.size * JellyfishLoadingModel.STRIDE)

        fun lowerEdge(timeSeconds: Double): Float {
            JellyfishLoadingModel.projectPointCloud(timeSeconds, buf)
            return rim.maxOf { buf[it * JellyfishLoadingModel.STRIDE + 1] }
        }

        val period = 2.0 * PI / JellyfishLoadingModel.PULSE_SPEED
        val edges = (0..240).map { lowerEdge(it * period / 240) }

        val firstFrame = lowerEdge(JellyfishLoadingModel.REST_TIME_SECONDS)
        assertTrue(
            "First frame bell rim $firstFrame crosses the midline only slightly",
            firstFrame in 0.50f..0.53f,
        )
        val shallowest = edges.min()
        assertTrue("Shallowest bell rim $shallowest stays near the midline", shallowest >= 0.48f)
        val deepest = edges.max()
        assertTrue("Deepest bell rim $deepest crosses the midline only slightly", deepest <= 0.63f)
    }

    @Test
    fun compactBellRimHoversJustPastTheMidlineThroughTheCycle() {
        val period = 2.0 * PI / JellyfishLoadingModel.PULSE_SPEED
        fun rimAt(t: Double) = JellyfishLoadingModel.compactBellPose(t).rimY
        val rims = (0..240).map { rimAt(it * period / 240) }

        val firstFrame = rimAt(JellyfishLoadingModel.REST_TIME_SECONDS)
        assertTrue(
            "First frame compact rim $firstFrame crosses the midline only slightly",
            firstFrame in 0.50f..0.53f,
        )
        val shallowest = rims.min()
        assertTrue("Shallowest compact bell rim $shallowest stays near the midline", shallowest >= 0.48f)
        val deepest = rims.max()
        assertTrue("Deepest compact bell rim $deepest crosses the midline only slightly", deepest <= 0.63f)
    }

    @Test
    fun pointCloudIncludesAllPartsAndIsDeterministic() {
        val points = JellyfishLoadingModel.pointCloud
        assertTrue(points.any { it.part == JellyfishPart.Bell })
        assertTrue(points.any { it.part == JellyfishPart.Core })
        assertTrue(points.any { it.part == JellyfishPart.OralArm })
        assertTrue(points.any { it.part == JellyfishPart.Tentacle })

        val bufA = FloatArray(points.size * JellyfishLoadingModel.STRIDE)
        val bufB = FloatArray(points.size * JellyfishLoadingModel.STRIDE)
        JellyfishLoadingModel.projectPointCloud(1.23, bufA)
        JellyfishLoadingModel.projectPointCloud(1.23, bufB)
        assertTrue(bufA.contentEquals(bufB))
    }

    @Test
    fun projectedPointCloudStaysWithinNormalizedBoundsAcrossCycle() {
        val points = JellyfishLoadingModel.pointCloud
        val buf = FloatArray(points.size * JellyfishLoadingModel.STRIDE)
        val samples = 24
        for (step in 0 until samples) {
            val t = step * (3.0 / samples)
            JellyfishLoadingModel.projectPointCloud(t, buf)
            for (i in points.indices) {
                val base = i * JellyfishLoadingModel.STRIDE
                val nx = buf[base]
                val ny = buf[base + 1]
                val radiusFactor = buf[base + 2]
                val alpha = buf[base + 3]

                assertTrue("nx=$nx finite at t=$t", nx.isFinite())
                assertTrue("ny=$ny finite at t=$t", ny.isFinite())
                assertTrue("nx=$nx in (0.02, 0.98) at t=$t", nx in 0.02f..0.98f)
                assertTrue("ny=$ny in (0.02, 0.98) at t=$t", ny in 0.02f..0.98f)
                assertTrue("radiusFactor=$radiusFactor > 0", radiusFactor > 0f)
                assertTrue("alpha=$alpha in [0, 1]", alpha in 0f..1f)
            }
        }
    }

    @Test
    fun bellRimGlowsBrighterThanTentacleTips() {
        val points = JellyfishLoadingModel.pointCloud
        val rimIndices = points.indices.filter { points[it].part == JellyfishPart.Bell && points[it].param >= 0.85f }
        val tipIndices = points.indices.filter { points[it].part == JellyfishPart.Tentacle && points[it].param >= 0.7f }
        assertTrue("Bell rim points exist", rimIndices.isNotEmpty())
        assertTrue("Tentacle tip points exist", tipIndices.isNotEmpty())

        val buf = FloatArray(points.size * JellyfishLoadingModel.STRIDE)
        for (t in listOf(0.0, 0.6, 1.2, 1.8)) {
            JellyfishLoadingModel.projectPointCloud(t, buf)
            val meanRimAlpha = rimIndices.map { buf[it * JellyfishLoadingModel.STRIDE + 3] }.average()
            val meanTipAlpha = tipIndices.map { buf[it * JellyfishLoadingModel.STRIDE + 3] }.average()
            assertTrue(
                "Rim ($meanRimAlpha) brighter than tentacle tips ($meanTipAlpha) at t=$t",
                meanRimAlpha > meanTipAlpha * 2.0,
            )
        }
    }

    @Test
    fun contractionWaveModulatesBellAndKeepsTentaclesAttached() {
        val period = 2.0 * PI / JellyfishLoadingModel.PULSE_SPEED
        var minWidth = Float.MAX_VALUE
        var maxWidth = Float.MIN_VALUE

        for (step in 0 until 24) {
            val t = step * (period / 24.0)
            val bell = JellyfishLoadingModel.compactBellPose(t)
            minWidth = minOf(minWidth, bell.halfWidth)
            maxWidth = maxOf(maxWidth, bell.halfWidth)

            for (tentacle in 0 until JellyfishLoadingModel.COMPACT_TENTACLE_COUNT) {
                val (rootX, rootY) = JellyfishLoadingModel.compactTentaclePoint(t, tentacle, 0f, bell)
                assertEquals("Tentacle $tentacle root attaches to rimY at t=$t", bell.rimY, rootY, 1e-4f)
                assertTrue(
                    "Tentacle $tentacle rootX=$rootX inside bell rim [${bell.centerX - bell.halfWidth}, ${bell.centerX + bell.halfWidth}]",
                    rootX in (bell.centerX - bell.halfWidth)..(bell.centerX + bell.halfWidth),
                )
            }
        }
        assertTrue("Bell halfWidth oscillates (span=${maxWidth - minWidth})", maxWidth - minWidth > 0.06f)
    }

    @Test
    fun compactGeometryStaysWithinBoundsAndAnimates() {
        val tipXsPerTentacle = Array(JellyfishLoadingModel.COMPACT_TENTACLE_COUNT) { mutableListOf<Float>() }
        for (step in 0 until 30) {
            val t = step * 0.1
            val bell = JellyfishLoadingModel.compactBellPose(t)
            assertTrue("apexY=${bell.apexY} in bounds", bell.apexY in 0.04f..0.96f)
            assertTrue("rimY=${bell.rimY} in bounds", bell.rimY in 0.04f..0.96f)
            assertTrue("leftX=${bell.centerX - bell.halfWidth} in bounds", bell.centerX - bell.halfWidth in 0.04f..0.96f)
            assertTrue("rightX=${bell.centerX + bell.halfWidth} in bounds", bell.centerX + bell.halfWidth in 0.04f..0.96f)

            for (tentacle in 0 until JellyfishLoadingModel.COMPACT_TENTACLE_COUNT) {
                for (seg in 0..JellyfishLoadingModel.COMPACT_TENTACLE_SEGMENTS) {
                    val s = seg.toFloat() / JellyfishLoadingModel.COMPACT_TENTACLE_SEGMENTS
                    val (x, y) = JellyfishLoadingModel.compactTentaclePoint(t, tentacle, s, bell)
                    assertTrue("compact tentacle x=$x in bounds", x in 0.04f..0.96f)
                    assertTrue("compact tentacle y=$y in bounds", y in 0.04f..0.96f)
                    if (seg == JellyfishLoadingModel.COMPACT_TENTACLE_SEGMENTS) tipXsPerTentacle[tentacle].add(x)
                }
            }
        }
        tipXsPerTentacle.forEachIndexed { idx, xs ->
            val span = (xs.maxOrNull() ?: 0f) - (xs.minOrNull() ?: 0f)
            assertTrue("Tentacle $idx tip sways over time (span=$span)", span > 0.05f)
        }
    }

    @Test
    fun slenderSilhouetteMatchesWebsiteProportions() {
        val points = JellyfishLoadingModel.pointCloud
        val buf = FloatArray(points.size * JellyfishLoadingModel.STRIDE)
        var relaxedRatio = Float.MAX_VALUE
        var relaxedHop = Float.MAX_VALUE
        var relaxedWidth = 0f
        var relaxedHeight = 0f
        var relaxedMinY = 0f
        var relaxedMaxY = 0f
        var widestRatio = 0f
        for (step in 0 until 24) {
            val t = step * 0.12
            JellyfishLoadingModel.projectPointCloud(t, buf)
            var minX = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            for (i in points.indices) {
                val base = i * JellyfishLoadingModel.STRIDE
                minX = minOf(minX, buf[base])
                maxX = maxOf(maxX, buf[base])
                minY = minOf(minY, buf[base + 1])
                maxY = maxOf(maxY, buf[base + 1])
            }
            val pcWidth = maxX - minX
            val pcHeight = maxY - minY
            // The hop deliberately compresses the curtain, so the website's slender proportion is
            // measured at the relaxed phase and the squashed widest pose is bounded separately.
            val ratio = pcWidth / pcHeight
            widestRatio = maxOf(widestRatio, ratio)
            val hop = abs(JellyfishLoadingModel.bodyHopY(t))
            if (hop < relaxedHop) {
                relaxedHop = hop
                relaxedRatio = ratio
                relaxedWidth = pcWidth
                relaxedHeight = pcHeight
                relaxedMinY = minY
                relaxedMaxY = maxY
            }

            val bell = JellyfishLoadingModel.compactBellPose(t)
            val (_, tipY) = JellyfishLoadingModel.compactTentaclePoint(t, 1, 1f, bell)
            val compactWidth = bell.halfWidth * 2f
            val compactHeight = tipY - bell.apexY
            assertTrue("Compact width ($compactWidth) < 0.75 * height ($compactHeight) at t=$t", compactWidth < 0.75f * compactHeight)
        }
        assertTrue("Relaxed point cloud width/height $relaxedRatio < 0.75 (width=$relaxedWidth, height=$relaxedHeight, y=$relaxedMinY..$relaxedMaxY)", relaxedRatio < 0.75f)
        assertTrue("Widest point cloud width/height $widestRatio < 0.80", widestRatio < 0.80f)
    }

    @Test
    fun compactJellyfishIsOpticallyCenteredVertically() {
        var relaxedMidpoint = Float.NaN
        var relaxedC = Float.MAX_VALUE
        for (step in 0 until 30) {
            val t = step * 0.1
            val bell = JellyfishLoadingModel.compactBellPose(t)
            val (_, longestTipY) = JellyfishLoadingModel.compactTentaclePoint(t, 1, 1f, bell)
            assertTrue("Bell apexY=${bell.apexY} does not crowd top edge at t=$t", bell.apexY >= 0.05f)
            // The dense bell is the visually heavy part; it settles below the box centre so its
            // lower edge crosses the mid-line, and the thin curtain runs long beneath it. The
            // relaxed silhouette midpoint therefore sits well below the box centre.
            val c = JellyfishLoadingModel.contractionWave(t, 0.9f)
            if (c < relaxedC) {
                relaxedC = c
                relaxedMidpoint = (bell.apexY + longestTipY) / 2f
            }
        }
        assertTrue("Rest midpoint=$relaxedMidpoint sits with the settled bell", relaxedMidpoint in 0.60f..0.68f)
    }

    @Test
    fun fillCompactTentacleMatchesCompactTentaclePoint() {
        val buf = FloatArray(JellyfishLoadingModel.COMPACT_TENTACLE_VERTICES * 2)
        for (t in listOf(0.0, 0.45, 1.35)) {
            val bell = JellyfishLoadingModel.compactBellPose(t)
            for (tentacle in 0 until JellyfishLoadingModel.COMPACT_TENTACLE_COUNT) {
                JellyfishLoadingModel.fillCompactTentacle(t, tentacle, bell, buf)
                for (seg in 0..JellyfishLoadingModel.COMPACT_TENTACLE_SEGMENTS) {
                    val s = seg.toFloat() / JellyfishLoadingModel.COMPACT_TENTACLE_SEGMENTS
                    val (expectedX, expectedY) = JellyfishLoadingModel.compactTentaclePoint(t, tentacle, s, bell)
                    assertEquals("x matches at t=$t, tentacle=$tentacle, seg=$seg", expectedX, buf[seg * 2], 1e-6f)
                    assertEquals("y matches at t=$t, tentacle=$tentacle, seg=$seg", expectedY, buf[seg * 2 + 1], 1e-6f)
                }
            }
        }
    }

    @Test
    fun compactBellDomeIsRoundedNotPointed() {
        val bell = JellyfishLoadingModel.compactBellPose(1.1)
        val out = FloatArray(JellyfishLoadingModel.COMPACT_BELL_OUTLINE_POINTS * 2)
        JellyfishLoadingModel.fillCompactBellOutline(bell, out)
        val apex = JellyfishLoadingModel.COMPACT_BELL_SEGMENTS

        assertEquals("Apex x", bell.centerX, out[apex * 2], 1e-4f)
        assertEquals("Apex y", bell.apexY, out[apex * 2 + 1], 1e-4f)
        val rimRadius = bell.halfWidth * JellyfishLoadingModel.bellRadius(1f)
        assertEquals("Left rim x", bell.centerX - rimRadius, out[0], 1e-4f)
        assertEquals("Left rim y", bell.rimY, out[1], 1e-4f)
        val rightRim = (JellyfishLoadingModel.COMPACT_BELL_OUTLINE_POINTS - 1) * 2
        assertEquals("Right rim x", bell.centerX + rimRadius, out[rightRim], 1e-4f)
        assertEquals("Right rim y", bell.rimY, out[rightRim + 1], 1e-4f)
        // The point-cloud rim tucks in slightly below its widest point.
        val wideT = (JellyfishLoadingModel.COMPACT_BELL_SEGMENTS - 1).toFloat() / JellyfishLoadingModel.COMPACT_BELL_SEGMENTS
        assertTrue(
            "Rim tucks inside the widest point",
            rimRadius <= bell.halfWidth * JellyfishLoadingModel.bellRadius(wideT) * 0.96f,
        )

        // A quarter of the way from apex to rim the dome already spans over half its half-width;
        // a pointed arch narrows to roughly 0.40 there.
        val quarterDrop = (out[(apex - 3) * 2 + 1] - bell.apexY) / (bell.rimY - bell.apexY)
        val quarterWidth = (bell.centerX - out[(apex - 3) * 2]) / bell.halfWidth
        assertTrue("Dome stays near the apex (drop=$quarterDrop)", quarterDrop < 0.10f)
        assertTrue("Dome stays wide near the apex (width=$quarterWidth)", quarterWidth > 0.48f)

        for (step in 0..JellyfishLoadingModel.COMPACT_BELL_SEGMENTS) {
            val left = apex - step
            val right = apex + step
            assertEquals("Dome y mirror at step=$step", out[left * 2 + 1], out[right * 2 + 1], 1e-5f)
            assertEquals(
                "Dome x mirror at step=$step",
                bell.centerX - out[left * 2],
                out[right * 2] - bell.centerX,
                1e-5f,
            )
            if (step > 0) {
                assertTrue("Dome descends monotonically", out[left * 2 + 1] > out[(left + 1) * 2 + 1])
                if (step < JellyfishLoadingModel.COMPACT_BELL_SEGMENTS) {
                    assertTrue("Dome widens monotonically", out[(left + 1) * 2] > out[left * 2])
                }
            }
        }
    }

    @Test
    fun lodThresholdSelectsCompactForSmallAndPointCloudForLarge() {
        assertFalse("Inline icon 14dp uses compact jellyfish", JellyfishLoadingModel.usePointCloud(14f))
        assertFalse("Inline icon 20dp uses compact jellyfish", JellyfishLoadingModel.usePointCloud(20f))
        assertTrue("Threshold 24dp uses point-cloud jellyfish", JellyfishLoadingModel.usePointCloud(24f))
        assertTrue("A 24 dp box measured as 23.9 dp stays point cloud", JellyfishLoadingModel.usePointCloud(23.9f))
        assertFalse("More than half a dp under the threshold stays compact", JellyfishLoadingModel.usePointCloud(23.4f))
        assertTrue("Schedules 40dp uses point-cloud jellyfish", JellyfishLoadingModel.usePointCloud(40f))
        assertTrue("Simulator waiting 48dp uses point-cloud jellyfish", JellyfishLoadingModel.usePointCloud(48f))
    }

    @Test
    fun bucketRepresentativesStayWithinHalfBucketError() {
        val alphaHalfStep = 1f / (2 * JellyfishLoadingModel.ALPHA_BUCKETS)
        for (i in 0..1000) {
            val alpha = i / 1000f
            val bucket = JellyfishLoadingModel.alphaBucket(alpha)
            assertTrue("alpha bucket $bucket in range", bucket in 0 until JellyfishLoadingModel.ALPHA_BUCKETS)
            assertEquals(
                "alpha bucket representative for $alpha",
                alpha,
                JellyfishLoadingModel.alphaBucketValue(bucket),
                alphaHalfStep + 1e-4f,
            )
        }

        val radiusSpan = JellyfishLoadingModel.RADIUS_MAX - JellyfishLoadingModel.RADIUS_MIN
        val radiusHalfStep = radiusSpan / (2 * JellyfishLoadingModel.RADIUS_BUCKETS)
        for (i in 0..1000) {
            val radiusFactor = JellyfishLoadingModel.RADIUS_MIN + i / 1000f * radiusSpan
            val bucket = JellyfishLoadingModel.radiusBucket(radiusFactor)
            assertTrue("radius bucket $bucket in range", bucket in 0 until JellyfishLoadingModel.RADIUS_BUCKETS)
            assertEquals(
                "radius bucket representative for $radiusFactor",
                radiusFactor,
                JellyfishLoadingModel.radiusBucketValue(bucket),
                radiusHalfStep + 1e-4f,
            )
        }
    }

    @Test
    fun projectedPointAttributesFitBucketRanges() {
        val points = JellyfishLoadingModel.pointCloud
        val buf = FloatArray(points.size * JellyfishLoadingModel.STRIDE)
        for (step in 0 until 48) {
            val t = step * (3.0 / 48)
            JellyfishLoadingModel.projectPointCloud(t, buf)
            for (i in points.indices) {
                val base = i * JellyfishLoadingModel.STRIDE
                val radiusFactor = buf[base + 2]
                val alpha = buf[base + 3]
                assertTrue(
                    "radiusFactor=$radiusFactor within batched range at t=$t",
                    radiusFactor in JellyfishLoadingModel.RADIUS_MIN..JellyfishLoadingModel.RADIUS_MAX,
                )
                JellyfishLoadingModel.radiusBucket(radiusFactor)
                JellyfishLoadingModel.alphaBucket(alpha)
            }
        }
    }
}
