package app.lody.android.chat

import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import app.lody.android.designsystem.LodyDarkColors
import app.lody.android.designsystem.LodyElevations
import app.lody.android.designsystem.LodyLightColors
import app.lody.android.designsystem.composeRadius
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageStackPresentationTest {
    @Test
    fun stackCardsUseAnOpaqueSurfaceDistinctFromTheCanvas() {
        for (colors in listOf(LodyLightColors, LodyDarkColors)) {
            val surface = imageCardSurfaceColor(colors)
            assertEquals(1f, surface.alpha, 0f)
            assertNotEquals(colors.bgBase, surface)
        }
        assertEquals(0xFFF2F2F2.toInt(), imageCardSurfaceColor(LodyLightColors).toArgb())
        assertEquals(0xFF29292B.toInt(), imageCardSurfaceColor(LodyDarkColors).toArgb())
    }

    @Test
    fun onlyTheTopCardInAStackShowsLoadingOrFailureStatus() {
        assertTrue(imageStackShowsCardStatus(0))
        assertFalse(imageStackShowsCardStatus(1))
        assertFalse(imageStackShowsCardStatus(2))
        assertFalse(imageStackShowsCardStatus(3))
    }

    @Test
    fun cardStackElevationUsesDesignSystemShadowToken() {
        val card = LodyElevations.card
        assertEquals(12.dp, card.blur)
        // iOS `ChatImageStackCell` uses `CALayer.shadowRadius = 6` / y 2; the Figma/CSS blur
        // halves into a 6 dp Compose radius, so the rendered scale matches iOS.
        assertEquals(6.dp, card.composeRadius)
        assertEquals(2.dp, card.y)
        assertEquals(LodyLightColors.shadowSm, card.color(LodyLightColors))
        assertEquals(LodyDarkColors.shadowSm, card.color(LodyDarkColors))
    }
}
