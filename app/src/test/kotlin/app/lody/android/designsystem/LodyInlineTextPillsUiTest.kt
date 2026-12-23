package app.lody.android.designsystem

import android.app.Application
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS-w412dp-h915dp-xxhdpi")
class LodyInlineTextPillsUiTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun resolveEffectiveFontSizePxCascadesNestedSpAndEmSpans() {
        var layout: TextLayoutResult? = null
        var density: Density? = null

        val text = buildAnnotatedString {
            withStyle(SpanStyle(fontSize = 16.sp)) {
                append("text ")
                withInlinePill(
                    SpanStyle(fontSize = 0.88.em),
                    LodyInlinePillStyles.inlineCode(Color.Gray),
                ) {
                    append("code")
                }
                append(" ")
                withInlinePill(
                    SpanStyle(fontSize = 0.85.em),
                    LodyInlinePillStyles.inlineBadge(Color.Green),
                ) {
                    append("Live")
                }
            }
        }

        compose.setContent {
            LodyTheme(darkTheme = false) {
                density = LocalDensity.current
                BasicText(
                    text = text,
                    style = LodyTheme.typography.reading,
                    onTextLayout = { layout = it },
                )
            }
        }
        compose.waitForIdle()

        val measured = requireNotNull(layout)
        val dens = requireNotNull(density)
        val ranges = extractInlinePillRanges(text)
        assertEquals(2, ranges.size)

        val expectedBasePx = with(dens) { 16.sp.toPx() }
        val codeFontPx = resolveEffectiveFontSizePx(measured, ranges[0].start, ranges[0].end, dens)
        val badgeFontPx = resolveEffectiveFontSizePx(measured, ranges[1].start, ranges[1].end, dens)

        assertEquals(expectedBasePx * 0.88f, codeFontPx, 0.05f)
        assertEquals(expectedBasePx * 0.85f, badgeFontPx, 0.05f)
    }

    @Test
    fun computeInlinePillRectsClampsAdjacentSingleSpacePillsWithoutOverlap() {
        var layout: TextLayoutResult? = null
        var density: Density? = null

        val text = buildAnnotatedString {
            withInlinePill(SpanStyle(color = Color.Blue), LodyInlinePillStyles.reference(Color.Cyan)) {
                append("@[file]")
            }
            append(" ")
            withInlinePill(SpanStyle(color = Color.Blue), LodyInlinePillStyles.reference(Color.Cyan)) {
                append("\$lody-update")
            }
        }

        compose.setContent {
            LodyTheme(darkTheme = false) {
                density = LocalDensity.current
                BasicText(
                    text = text,
                    style = LodyTheme.typography.body,
                    onTextLayout = { layout = it },
                )
            }
        }
        compose.waitForIdle()

        val measured = requireNotNull(layout)
        val dens = requireNotNull(density)
        val rects = computeInlinePillRects(measured, extractInlinePillRanges(text), dens)
        assertEquals(2, rects.size)

        val minGapPx = with(dens) { 1.5.dp.toPx() }
        val first = rects[0].second
        val second = rects[1].second
        assertTrue(
            "Adjacent single-space pills must keep at least ${minGapPx}px gap (first.right=${first.right}, second.left=${second.left})",
            second.left - first.right >= minGapPx - 0.1f,
        )

        // Body 16sp/22sp pill height should be close to ~20.2dp (18.5..22dp) and stay within lineTop..lineBottom.
        val heightDp = with(dens) { (first.bottom - first.top).toDp().value }
        assertTrue("Expected pill height ~20dp in 22sp body, was ${heightDp}dp", heightDp in 18.5f..22f)
    }

    @Test
    fun ellipsizedPillIncludesTrailingEllipsisWhenTruncatedMidPill() {
        var layout: TextLayoutResult? = null
        var density: Density? = null

        val text = buildAnnotatedString {
            append("Start ")
            withInlinePill(SpanStyle(color = Color.Blue), LodyInlinePillStyles.reference(Color.Cyan)) {
                append("\$lody-update-very-long-skill-name")
            }
        }

        compose.setContent {
            LodyTheme(darkTheme = false) {
                density = LocalDensity.current
                BasicText(
                    text = text,
                    style = LodyTheme.typography.body,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(150.dp),
                    onTextLayout = { layout = it },
                )
            }
        }
        compose.waitForIdle()

        val measured = requireNotNull(layout)
        val dens = requireNotNull(density)
        assertTrue("Line 0 must be ellipsized", measured.isLineEllipsized(0))

        val ranges = extractInlinePillRanges(text)
        val visibleLineEnd = measured.getLineEnd(0, visibleEnd = true)
        assertTrue(ranges[0].start < visibleLineEnd && ranges[0].end > visibleLineEnd)

        val rects = computeInlinePillRects(measured, ranges, dens)
        assertEquals(1, rects.size)
        val rect = rects[0].second
        val lastVisibleCharRight = measured.getBoundingBox(visibleLineEnd - 1).right
        val padPx = with(dens) { ranges[0].style.horizontalPad.toPx() }
        val lineRight = measured.getLineRight(0)

        assertTrue(
            "Ellipsized pill right (${rect.right}) must cover lineRight ($lineRight)",
            rect.right >= lineRight - 0.1f,
        )
        assertTrue(
            "Ellipsized pill right (${rect.right}) must exceed last visible char + pad (${lastVisibleCharRight + padPx})",
            rect.right > lastVisibleCharRight + padPx,
        )
    }

    @Test
    fun pillBeforeTrailingEllipsisDoesNotStretchToLineEnd() {
        var layout: TextLayoutResult? = null
        var density: Density? = null

        val text = buildAnnotatedString {
            withInlinePill(SpanStyle(color = Color.Blue), LodyInlinePillStyles.reference(Color.Cyan)) {
                append("@tag")
            }
            append(" followed by a very long trailing prose segment that ellipsizes at the end")
        }

        compose.setContent {
            LodyTheme(darkTheme = false) {
                density = LocalDensity.current
                BasicText(
                    text = text,
                    style = LodyTheme.typography.body,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(180.dp),
                    onTextLayout = { layout = it },
                )
            }
        }
        compose.waitForIdle()

        val measured = requireNotNull(layout)
        val dens = requireNotNull(density)
        assertTrue("Line 0 must be ellipsized", measured.isLineEllipsized(0))

        val ranges = extractInlinePillRanges(text)
        val visibleLineEnd = measured.getLineEnd(0, visibleEnd = true)
        assertTrue("Pill must end before visibleLineEnd", ranges[0].end <= visibleLineEnd)

        val rects = computeInlinePillRects(measured, ranges, dens)
        assertEquals(1, rects.size)
        val rect = rects[0].second
        val expectedRight = measured.getBoundingBox(ranges[0].end - 1).right + with(dens) { ranges[0].style.horizontalPad.toPx() }
        val lineRight = measured.getLineRight(0)

        assertEquals(expectedRight, rect.right, 0.5f)
        assertTrue("Pill before ellipsis (${rect.right}) must not stretch to lineRight ($lineRight)", rect.right < lineRight - 5f)
    }
}
