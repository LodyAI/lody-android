package app.lody.android.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

/**
 * Hairline outline for popovers, and for floating capsules where glass is unsupported: softened in
 * light mode so `#D2D2D2` on white matches iOS glass edges, while dark mode keeps full
 * `borderSubtle` contrast.
 */
@Composable
fun lodyFloatingOutlineColor(): Color {
    val colors = LodyTheme.colors
    return if (colors.bgOverlay.luminance() > 0.5f) colors.borderSubtle.copy(alpha = 0.5f) else colors.borderSubtle
}

/** Whether the active palette is the dark one, which the glass tones differently. */
@Composable
internal fun lodyNight(): Boolean = LodyTheme.colors.bgBase.luminance() < 0.5f

/**
 * Floating surface: the Android counterpart of iOS Liquid Glass. On API 33+ it is glass
 * (`LodyGlass.kt`), which draws its own tone, edge and shadow, so [elevation], [outline] and
 * [surfaceAlpha] apply only below API 33, where the surface is the overlay fill (optionally
 * translucent) with a drop shadow and hairline outline. [fillAlpha] instead lays that overlay fill
 * over the glass itself; leave it at 0 for pure glass and raise it only for a control that, as on
 * iOS, has to read as a solid frosted button rather than a lens. [press], 0 to 1, whitens the glass
 * as a pressed iOS bar does. Apply before padding so the surface wraps the content; content is clipped
 * to [shape].
 */
@Composable
fun Modifier.lodyFloatingSurface(
    shape: Shape = CircleShape,
    elevation: LodyElevation = LodyElevations.sm,
    outline: Boolean = true,
    surfaceAlpha: Float = 1f,
    fillAlpha: Float = 0f,
    press: Float = 0f,
    bounds: (() -> Rect)? = null,
    cornerRadiusPx: (() -> Float)? = null,
    pressAmount: (() -> Float)? = null,
): Modifier {
    val colors = LodyTheme.colors
    if (lodyGlassSupported) {
        val page = LocalLodyGlassPage.current ?: colors.bgBase
        val glass = lodyGlass(LocalLodyBackdrop.current, shape, page, lodyNight(), press, bounds, cornerRadiusPx, pressAmount)
        if (bounds != null) {
            val overlayAlpha = fillAlpha.coerceIn(0f, 1f)
            if (overlayAlpha <= 0f) return glass
            val overlayColor = colors.bgOverlay.copy(alpha = overlayAlpha)
            return glass.drawBehind {
                val rect = bounds()
                if (rect.width > 0f && rect.height > 0f) {
                    val corner = (cornerRadiusPx?.invoke() ?: when (val outline = shape.createOutline(rect.size, layoutDirection, this)) {
                        is Outline.Rounded -> outline.roundRect.topLeftCornerRadius.x
                        is Outline.Rectangle -> 0f
                        is Outline.Generic -> 0f
                    }).coerceIn(0f, rect.size.minDimension / 2f)
                    drawRoundRect(
                        color = overlayColor,
                        topLeft = rect.topLeft,
                        size = rect.size,
                        cornerRadius = CornerRadius(corner, corner),
                    )
                }
            }
        }
        val clipped = glass.clip(shape)
        // iOS's control glass is frosted nearly opaque, while a small control's glass shows the page
        // itself; [fillAlpha] lays the overlay fill over the glass for controls that must read solid.
        return if (fillAlpha > 0f) clipped.background(colors.bgOverlay.copy(alpha = fillAlpha.coerceIn(0f, 1f)), shape) else clipped
    }
    val surface = dropShadow(shape, elevation.shadow())
        .clip(shape)
        .background(colors.bgOverlay.copy(alpha = surfaceAlpha), shape)
    return if (outline) surface.border(0.5.dp, lodyFloatingOutlineColor(), shape) else surface
}

/** A capsule [lodyFloatingSurface], for bar items and round controls. */
@Composable
fun Modifier.lodyFloatingCapsule(
    elevation: LodyElevation = LodyElevations.sm,
    outline: Boolean = true,
    surfaceAlpha: Float = 1f,
    fillAlpha: Float = 0f,
    press: Float = 0f,
    bounds: (() -> Rect)? = null,
    pressAmount: (() -> Float)? = null,
): Modifier = lodyFloatingSurface(CircleShape, elevation, outline, surfaceAlpha, fillAlpha, press, bounds, pressAmount = pressAmount)

/**
 * The selection inside a floating surface (a selected tab): drawn from the glass around it on
 * API 33+, otherwise a `fillSelected` fill. Apply before the selection's own clip and content.
 */
@Composable
fun Modifier.lodyFloatingSelection(
    shape: Shape = CircleShape,
    layerSize: IntSize? = null,
    alpha: () -> Float = { 1f },
): Modifier = lodyGlassMark(shape, LodyTheme.colors.fillSelected, lodyNight(), alpha, layerSize)
