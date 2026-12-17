package app.lody.android.designsystem

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertRangeInfoEquals
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LodyLinearProgressIndicatorTest {
    @get:Rule val compose = createComposeRule()

    @Test fun coerceProgressFractionClampsAndSanitizes() {
        assertEquals(0f, coerceProgressFraction(0f), 0f)
        assertEquals(0.42f, coerceProgressFraction(0.42f), 1e-6f)
        assertEquals(1f, coerceProgressFraction(1f), 0f)
        assertEquals(0f, coerceProgressFraction(Float.NaN), 0f)
        assertEquals(0f, coerceProgressFraction(Float.NEGATIVE_INFINITY), 0f)
        assertEquals(0f, coerceProgressFraction(-0.5f), 0f)
        assertEquals(0f, coerceProgressFraction(-0.0f), 0f)
        assertEquals(1f, coerceProgressFraction(Float.POSITIVE_INFINITY), 0f)
        assertEquals(1f, coerceProgressFraction(1.75f), 0f)
    }

    @Test fun geometrySkipsForegroundAtZeroAndSupportsRtl() {
        assertNull(computeProgressBarGeometry(0f, 12f, 0.5f, isRtl = false))
        assertNull(computeProgressBarGeometry(100f, 0f, 0.5f, isRtl = false))

        val zero = computeProgressBarGeometry(100f, 12f, 0f, isRtl = false)
        assertNotNull(zero)
        assertEquals(0f, zero!!.fillWidth, 0f)
        assertEquals(6f, zero.cornerRadius, 0f)

        val ltr = computeProgressBarGeometry(100f, 12f, 0.4f, isRtl = false)!!
        assertEquals(0f, ltr.startX, 1e-5f)
        assertEquals(40f, ltr.fillWidth, 1e-5f)

        val rtl = computeProgressBarGeometry(100f, 12f, 0.4f, isRtl = true)!!
        assertEquals(60f, rtl.startX, 1e-5f)
        assertEquals(40f, rtl.fillWidth, 1e-5f)

        val fullRtl = computeProgressBarGeometry(100f, 12f, 1f, isRtl = true)!!
        assertEquals(0f, fullRtl.startX, 1e-5f)
        assertEquals(100f, fullRtl.fillWidth, 1e-5f)
    }

    @Test fun defaultHeightAndRangeSemanticsForZeroMidAndFull() {
        compose.setContent {
            LodyTheme {
                LodyLinearProgressIndicator(
                    progress = { 0f },
                    modifier = Modifier.fillMaxWidth().testTag("zero"),
                )
                LodyLinearProgressIndicator(
                    progress = { 0.5f },
                    modifier = Modifier.fillMaxWidth().testTag("mid"),
                )
                LodyLinearProgressIndicator(
                    progress = 1f,
                    modifier = Modifier.fillMaxWidth().testTag("full"),
                )
            }
        }

        compose.onNodeWithTag("zero")
            .assertHeightIsEqualTo(LodySize.progress)
            .assertRangeInfoEquals(ProgressBarRangeInfo(0f, 0f..1f))
        compose.onNodeWithTag("mid")
            .assertHeightIsEqualTo(LodySize.progress)
            .assertRangeInfoEquals(ProgressBarRangeInfo(0.5f, 0f..1f))
        compose.onNodeWithTag("full")
            .assertHeightIsEqualTo(LodySize.progress)
            .assertRangeInfoEquals(ProgressBarRangeInfo(1f, 0f..1f))
    }

    @Test fun fillMaxWidthWithoutHeightDrawsNonZeroPixelsAndExposesNonZeroBounds() {
        var drawnWidth = 0f
        var drawnHeight = 0f
        lateinit var hostView: View

        compose.setContent {
            hostView = LocalView.current
            LodyTheme {
                Box(Modifier.width(200.dp).background(Color.White)) {
                    LodyLinearProgressIndicator(
                        progress = { 0.5f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .drawWithContent {
                                drawnWidth = size.width
                                drawnHeight = size.height
                                drawContent()
                            }
                            .testTag("fillMax"),
                        color = Color.Red,
                        trackColor = Color.Blue,
                    )
                }
            }
        }

        compose.waitForIdle()
        val node = compose.onNodeWithTag("fillMax")
        node.assertRangeInfoEquals(ProgressBarRangeInfo(0.5f, 0f..1f))
        val bounds = node.fetchSemanticsNode().boundsInRoot
        assertTrue("Expected positive bounds width, got ${bounds.width}", bounds.width > 0f)
        assertTrue("Expected positive bounds height, got ${bounds.height}", bounds.height > 0f)

        val bitmap = Bitmap.createBitmap(hostView.width, hostView.height, Bitmap.Config.ARGB_8888)
        hostView.draw(AndroidCanvas(bitmap))
        assertTrue("Expected positive DrawScope width, got $drawnWidth", drawnWidth > 0f)
        assertTrue("Expected positive DrawScope height, got $drawnHeight", drawnHeight > 0f)
        val midY = ((bounds.top + bounds.bottom) / 2f).toInt()
        val leftFillX = (bounds.left + bounds.width * 0.25f).toInt()
        val rightTrackX = (bounds.left + bounds.width * 0.75f).toInt()
        assertEquals(Color.Red.toArgb(), bitmap.getPixel(leftFillX, midY))
        assertEquals(Color.Blue.toArgb(), bitmap.getPixel(rightTrackX, midY))
    }

    @Test fun zeroProgressDrawsTrackWithoutForegroundPixels() {
        lateinit var hostView: View

        compose.setContent {
            hostView = LocalView.current
            LodyTheme {
                Box(Modifier.width(120.dp).background(Color.White)) {
                    LodyLinearProgressIndicator(
                        progress = { 0f },
                        modifier = Modifier.fillMaxWidth().testTag("zeroBar"),
                        color = Color.Red,
                        trackColor = Color.Blue,
                    )
                }
            }
        }

        compose.waitForIdle()
        val bounds = compose.onNodeWithTag("zeroBar").fetchSemanticsNode().boundsInRoot
        val bitmap = Bitmap.createBitmap(hostView.width, hostView.height, Bitmap.Config.ARGB_8888)
        hostView.draw(AndroidCanvas(bitmap))
        val midY = ((bounds.top + bounds.bottom) / 2f).toInt()
        val midX = ((bounds.left + bounds.right) / 2f).toInt()
        assertEquals(Color.Blue.toArgb(), bitmap.getPixel(midX, midY))
        for (x in bounds.left.toInt() until bounds.right.toInt()) {
            assertTrue("Did not expect foreground pixel at x=$x for 0% progress", bitmap.getPixel(x, midY) != Color.Red.toArgb())
        }
    }

    @Test fun sizingSupportsDefaultWidthCompactWidthAndCustomHeightOverride() {
        compose.setContent {
            LodyTheme {
                LodyLinearProgressIndicator(
                    progress = { 0.3f },
                    modifier = Modifier.testTag("default"),
                )
                LodyLinearProgressIndicator(
                    progress = { 0.6f },
                    modifier = Modifier.width(LodySize.controlSm).testTag("compact"),
                )
                LodyLinearProgressIndicator(
                    progress = { 0.8f },
                    modifier = Modifier.fillMaxWidth().height(10.dp).testTag("customHeight"),
                )
            }
        }

        compose.onNodeWithTag("default")
            .assertWidthIsEqualTo(240.dp)
            .assertHeightIsEqualTo(LodySize.progress)
        compose.onNodeWithTag("compact")
            .assertWidthIsEqualTo(LodySize.controlSm)
            .assertHeightIsEqualTo(LodySize.progress)
        compose.onNodeWithTag("customHeight")
            .assertHeightIsEqualTo(10.dp)
    }

    @Test fun clampsOutOfRangeAndNaNInSemanticsAndPreservesContentDescription() {
        compose.setContent {
            LodyTheme {
                LodyLinearProgressIndicator(
                    progress = { Float.NaN },
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "Context: 0%" }
                        .testTag("nan"),
                )
                LodyLinearProgressIndicator(
                    progress = { -0.25f },
                    modifier = Modifier.fillMaxWidth().testTag("negative"),
                )
                LodyLinearProgressIndicator(
                    progress = { 2.5f },
                    modifier = Modifier.fillMaxWidth().testTag("over"),
                )
            }
        }

        compose.onNodeWithContentDescription("Context: 0%")
            .assertRangeInfoEquals(ProgressBarRangeInfo(0f, 0f..1f))
        compose.onNodeWithTag("negative")
            .assertRangeInfoEquals(ProgressBarRangeInfo(0f, 0f..1f))
        compose.onNodeWithTag("over")
            .assertRangeInfoEquals(ProgressBarRangeInfo(1f, 0f..1f))
    }

    @Test fun clearAndSetSemanticsAllowsCompactRowWithoutProgressPollution() {
        var clicked = false
        compose.setContent {
            LodyTheme {
                Row(
                    modifier = Modifier
                        .clickable(role = Role.Button) { clicked = true }
                        .semantics { contentDescription = "Open quota details" },
                ) {
                    Text("5h")
                    LodyLinearProgressIndicator(
                        progress = { 0.82f },
                        modifier = Modifier.width(LodySize.controlSm).clearAndSetSemantics {},
                    )
                    Text("82%")
                }
            }
        }

        val rowNode = compose.onNode(hasClickAction())
        rowNode.performClick()
        assertTrue(clicked)
        val semanticsConfig = rowNode.fetchSemanticsNode().config
        assertNull(semanticsConfig.getOrNull(SemanticsProperties.ProgressBarRangeInfo))
        assertEquals(listOf("Open quota details"), semanticsConfig.getOrNull(SemanticsProperties.ContentDescription))
    }
}
