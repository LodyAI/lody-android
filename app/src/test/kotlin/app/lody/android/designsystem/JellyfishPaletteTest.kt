package app.lody.android.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JellyfishPaletteTest {
    private val base = Color(0xFF3A7BD5)

    @Test
    fun lightModeUsesBaseColorForEveryBucket() {
        val palette = jellyfishPalette(base, isDark = false)
        assertNull("Light mode has no white-lift ramp", palette.highlight)
        for (bucket in 0 until JellyfishLoadingModel.ALPHA_BUCKETS) {
            assertEquals("Bucket $bucket uses the base color", base.toArgb(), palette.dotArgb[bucket])
        }
    }

    @Test
    fun darkModeLiftsBucketsAboveTheHighlightThreshold() {
        val palette = jellyfishPalette(base, isDark = true)
        assertNotNull("Dark mode builds the white-lift ramp", palette.highlight)
        val baseArgb = base.toArgb()
        // Bucket centres: 0.0625, 0.1875, 0.3125, ...; the ramp starts only above 0.30 and its
        // first level is the base color itself.
        assertEquals("Bucket 0 keeps the base color", baseArgb, palette.dotArgb[0])
        assertEquals("Bucket 1 keeps the base color", baseArgb, palette.dotArgb[1])
        assertEquals("Bucket 2 sits on ramp level 0", baseArgb, palette.dotArgb[2])
        assertTrue(
            "Bucket 3 is lifted toward white",
            Color(palette.dotArgb[3]).luminance() > base.luminance(),
        )
        assertTrue(
            "Bucket 7 is lifted further than bucket 3",
            Color(palette.dotArgb[7]).luminance() > Color(palette.dotArgb[3]).luminance(),
        )
    }

    @Test
    fun darkModeKeepsBrightColorsFlat() {
        val bright = Color.White
        val palette = jellyfishPalette(bright, isDark = true)
        assertNull("Bright colors need no ramp", palette.highlight)
        for (bucket in 0 until JellyfishLoadingModel.ALPHA_BUCKETS) {
            assertEquals("Bucket $bucket stays white", bright.toArgb(), palette.dotArgb[bucket])
        }
    }

    @Test
    fun highlightLevelClampsToTheRamp() {
        assertEquals("At the threshold the ramp starts at level 0", 0, highlightIndex(0.30f))
        assertEquals("Below the threshold the ramp stays at level 0", 0, highlightIndex(0.10f))
        assertEquals("Full alpha reaches the last level", 15, highlightIndex(1f))
        assertEquals("Overshooting the ramp clamps to the last level", 15, highlightIndex(2f))
    }
}
