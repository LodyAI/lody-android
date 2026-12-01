package app.lody.android.designsystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class JellyfishLoadingModelTest {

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

            for (tentacle in 0 until 3) {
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
        val tipXsPerTentacle = Array(3) { mutableListOf<Float>() }
        for (step in 0 until 30) {
            val t = step * 0.1
            val bell = JellyfishLoadingModel.compactBellPose(t)
            assertTrue("apexY=${bell.apexY} in bounds", bell.apexY in 0.04f..0.96f)
            assertTrue("rimY=${bell.rimY} in bounds", bell.rimY in 0.04f..0.96f)
            assertTrue("leftX=${bell.centerX - bell.halfWidth} in bounds", bell.centerX - bell.halfWidth in 0.04f..0.96f)
            assertTrue("rightX=${bell.centerX + bell.halfWidth} in bounds", bell.centerX + bell.halfWidth in 0.04f..0.96f)

            for (tentacle in 0 until 3) {
                for (seg in 0..5) {
                    val s = seg / 5f
                    val (x, y) = JellyfishLoadingModel.compactTentaclePoint(t, tentacle, s, bell)
                    assertTrue("compact tentacle x=$x in bounds", x in 0.04f..0.96f)
                    assertTrue("compact tentacle y=$y in bounds", y in 0.04f..0.96f)
                    if (seg == 5) tipXsPerTentacle[tentacle].add(x)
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
            assertTrue("Point cloud width ($pcWidth) < 0.75 * height ($pcHeight) at t=$t", pcWidth < 0.75f * pcHeight)

            val bell = JellyfishLoadingModel.compactBellPose(t)
            val (_, tipY) = JellyfishLoadingModel.compactTentaclePoint(t, 1, 1f, bell)
            val compactWidth = bell.halfWidth * 2f
            val compactHeight = tipY - bell.apexY
            assertTrue("Compact width ($compactWidth) < 0.75 * height ($compactHeight) at t=$t", compactWidth < 0.75f * compactHeight)
        }
    }

    @Test
    fun compactJellyfishIsOpticallyCenteredVertically() {
        for (step in 0 until 30) {
            val t = step * 0.1
            val bell = JellyfishLoadingModel.compactBellPose(t)
            val (_, centerTipY) = JellyfishLoadingModel.compactTentaclePoint(t, 1, 1f, bell)
            val midpoint = (bell.apexY + centerTipY) / 2f
            assertTrue("Bell apexY=${bell.apexY} does not crowd top edge at t=$t", bell.apexY >= 0.12f)
            assertTrue("Vertical midpoint=$midpoint balanced around box center at t=$t", midpoint in 0.49f..0.59f)
        }
    }

    @Test
    fun fillCompactTentacleMatchesCompactTentaclePoint() {
        val buf = FloatArray(JellyfishLoadingModel.COMPACT_TENTACLE_VERTICES * 2)
        for (t in listOf(0.0, 0.45, 1.35)) {
            val bell = JellyfishLoadingModel.compactBellPose(t)
            for (tentacle in 0 until 3) {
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
    fun lodThresholdSelectsCompactForSmallAndPointCloudForLarge() {
        assertFalse("HomeSyncPill 14dp uses compact jellyfish", JellyfishLoadingModel.usePointCloud(14f))
        assertFalse("Inline icon 24dp uses compact jellyfish", JellyfishLoadingModel.usePointCloud(24f))
        assertTrue("Threshold 32dp uses point-cloud jellyfish", JellyfishLoadingModel.usePointCloud(32f))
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
