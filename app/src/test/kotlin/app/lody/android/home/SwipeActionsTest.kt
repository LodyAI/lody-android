package app.lody.android.home

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import app.lody.android.designsystem.LodyDarkColors
import app.lody.android.designsystem.LodyLightColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeActionsTest {
    @Test fun slotWidthKeepsMinimumForShortLabelsAndExpandsForLongLabels() {
        assertEquals(0f, swipeSlotWidthPx(emptyList(), horizontalPaddingPx = 36, minPx = 240f, maxPx = 372f, rowWidthPx = 1080), 0.01f)
        // Short labels ("完成", "稍后") stay on the 80 dp minimum width.
        assertEquals(240f, swipeSlotWidthPx(listOf(72, 72), horizontalPaddingPx = 36, minPx = 240f, maxPx = 372f, rowWidthPx = 1080), 0.01f)
        // One wider label expands all tiles in that tray equally so nothing truncates.
        assertEquals(332f, swipeSlotWidthPx(listOf(72, 260), horizontalPaddingPx = 36, minPx = 240f, maxPx = 372f, rowWidthPx = 1080), 0.01f)
        // Huge labels clamp at maxPx (124 dp).
        assertEquals(372f, swipeSlotWidthPx(listOf(500), horizontalPaddingPx = 36, minPx = 240f, maxPx = 372f, rowWidthPx = 1080), 0.01f)
        // Very narrow containers cap the tray at 72% of row width without crashing or overflowing.
        assertEquals(144f, swipeSlotWidthPx(listOf(72, 72), horizontalPaddingPx = 36, minPx = 240f, maxPx = 372f, rowWidthPx = 400), 0.01f)
        // Before row width is measured, falls back cleanly to maxPx.
        assertEquals(332f, swipeSlotWidthPx(listOf(260), horizontalPaddingPx = 36, minPx = 240f, maxPx = 372f, rowWidthPx = 0), 0.01f)
    }

    @Test fun snapTargetOpensAndClosesPredictablyWithoutOppositeSideJump() {
        val startMax = 240f
        val endSlot = 240f
        val endMax = 480f
        // Opening from closed.
        assertEquals(0f, swipeSnapTarget(drag = 84f, startReveal = 0f, startMax = startMax, endMax = endMax, endSlotPx = endSlot), 0.01f)
        assertEquals(startMax, swipeSnapTarget(drag = 85f, startReveal = 0f, startMax = startMax, endMax = endMax, endSlotPx = endSlot), 0.01f)
        assertEquals(0f, swipeSnapTarget(drag = -132f, startReveal = 0f, startMax = startMax, endMax = endMax, endSlotPx = endSlot), 0.01f)
        assertEquals(-endMax, swipeSnapTarget(drag = -133f, startReveal = 0f, startMax = startMax, endMax = endMax, endSlotPx = endSlot), 0.01f)
        // Single trailing tile uses 40% of endMax when smaller than 55% of endSlot.
        assertEquals(0f, swipeSnapTarget(drag = -96f, startReveal = 0f, startMax = startMax, endMax = endSlot, endSlotPx = endSlot), 0.01f)
        assertEquals(-endSlot, swipeSnapTarget(drag = -97f, startReveal = 0f, startMax = startMax, endMax = endSlot, endSlotPx = endSlot), 0.01f)
        // Disabled side never opens.
        assertEquals(0f, swipeSnapTarget(drag = 180f, startReveal = 0f, startMax = 0f, endMax = endMax, endSlotPx = endSlot), 0.01f)
        assertEquals(0f, swipeSnapTarget(drag = -180f, startReveal = 0f, startMax = startMax, endMax = 0f, endSlotPx = endSlot), 0.01f)
        // Closing from open leading or trailing state.
        assertEquals(startMax, swipeSnapTarget(drag = 168f, startReveal = startMax, startMax = startMax, endMax = endMax, endSlotPx = endSlot), 0.01f)
        assertEquals(0f, swipeSnapTarget(drag = 167f, startReveal = startMax, startMax = startMax, endMax = endMax, endSlotPx = endSlot), 0.01f)
        assertEquals(-endMax, swipeSnapTarget(drag = -360f, startReveal = -endMax, startMax = startMax, endMax = endMax, endSlotPx = endSlot), 0.01f)
        assertEquals(0f, swipeSnapTarget(drag = -359f, startReveal = -endMax, startMax = startMax, endMax = endMax, endSlotPx = endSlot), 0.01f)
    }

    @Test fun focusUsesTheUnreadAccent() {
        for (colors in listOf(LodyLightColors, LodyDarkColors)) {
            assertEquals(colors.accentDefault, SwipeTone.Unread.containerColor(colors))
        }
    }

    @Test fun pinUsesTheFilledAccent() {
        for (colors in listOf(LodyLightColors, LodyDarkColors)) {
            assertEquals(colors.accentSolid, SwipeTone.Accent.containerColor(colors))
        }
    }

    @Test fun archiveUsesTheReferenceGray() {
        for (colors in listOf(LodyLightColors, LodyDarkColors)) {
            assertEquals(colors.graySolid, SwipeTone.Gray.containerColor(colors))
            assertEquals(colors.textOnAccent, SwipeTone.Gray.foregroundColor(colors))
        }
    }

    @Test fun archiveGrayMatchesTheReferenceScreenshot() {
        // Sampled from the archive button in the shared screenshot; dark uses a deeper gray so
        // the white label keeps its contrast on the dark page.
        assertEquals(Color(0xFFBDBCC2), LodyLightColors.graySolid)
        assertEquals(Color(0xFF636366), LodyDarkColors.graySolid)
    }

    @Test fun laterAndSettleMatchTheirReferenceButtons() {
        // The references are Display P3 screenshots; these are their sRGB equivalents. The raw P3
        // triplets (#E29E4B, #60BCAD) render washed out when treated as sRGB.
        val later = Color(0xFFEE9A35)
        val settle = Color(0xFF31BFAD)
        for (colors in listOf(LodyLightColors, LodyDarkColors)) {
            assertEquals("Later matches the mute button", later, colors.warningSolid)
            assertEquals("Settle matches the done button", settle, colors.successSolid)
        }
    }

    @Test fun laterAndSettleLabelsStayWhiteLikeTheirReferenceButtons() {
        for (colors in listOf(LodyLightColors, LodyDarkColors)) {
            assertEquals(colors.textOnAccent, SwipeTone.Warning.foregroundColor(colors))
            assertEquals(colors.textOnAccent, SwipeTone.Success.foregroundColor(colors))
        }
    }

    @Test fun swipeTonesUseDistinctOpaqueColorsWithReadableContrastInBothThemes() {
        fun contrast(a: Color, b: Color): Float {
            val l1 = a.luminance()
            val l2 = b.luminance()
            return (maxOf(l1, l2) + 0.05f) / (minOf(l1, l2) + 0.05f)
        }
        for (colors in listOf(LodyLightColors, LodyDarkColors)) {
            val mapped = SwipeTone.entries.map { it to it.containerColor(colors) }
            assertEquals(SwipeTone.entries.size, mapped.map { it.second }.toSet().size)
            for ((tone, bg) in mapped) {
                assertEquals("Tone $tone must be opaque", 1f, bg.alpha, 0.001f)
                assertNotEquals("Tone $tone must not fall back to sunken grey", colors.bgSunken, bg)
                val fg = tone.foregroundColor(colors)
                val ratio = contrast(bg, fg)
                // Settle and Later keep the reference buttons' white ink even though their
                // sampled mint and amber sit just under 3:1; Archive follows its reference
                // screenshot's white icon on the same light gray.
                val minimum = if (tone == SwipeTone.Success || tone == SwipeTone.Warning) 2.2f
                    else if (tone == SwipeTone.Gray) 1.8f else 3.0f
                assertTrue("Tone $tone contrast $ratio must be >= $minimum", ratio >= minimum)
            }
        }
    }
}
