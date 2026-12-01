package app.lody.android.today

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import app.lody.android.designsystem.LodyDarkColors
import app.lody.android.designsystem.LodyTheme

/**
 * Scoped 1:1 Web / iOS Today palette (soft neutral canvas and restrained accent).
 * Applies strictly inside Today screens and sub-components without altering global app colors.
 */
@Immutable
data class TodayColors(
    val background: Color,
    val elevatedSurface: Color,
    val label: Color,
    val secondaryLabel: Color,
    val tertiaryLabel: Color,
    val separator: Color,
    val accent: Color,
    val onAccent: Color,
    val mentionFill: Color,
    val mentionSelectedFill: Color,
    val mentionSelectedStroke: Color,
    val mentionDoneFill: Color,
    val checkboxDoneFill: Color,
    val toolbarChipFill: Color,
    val cardFill: Color,
    val memberBannerFill: Color,
    val blockSelectionFill: Color,
    val memberAvatarFill: Color,
    val danger: Color,
    val dangerFill: Color,
)

object TodayPalette {
    private val Light = TodayColors(
        background = Color(0xFFF9F9F9),
        elevatedSurface = Color(0xFFFFFFFF),
        label = Color(0xFF1C1C1C),
        secondaryLabel = Color(0xFF767676),
        tertiaryLabel = Color(0xFF9E9E9E),
        separator = Color(0xFFEAEAEA),
        accent = Color(0xFF5B8DEF),
        onAccent = Color(0xFFFFFFFF),
        mentionFill = Color(0xFF5B8DEF).copy(alpha = 0.10f),
        mentionSelectedFill = Color(0xFF5B8DEF).copy(alpha = 0.26f),
        mentionSelectedStroke = Color(0xFF5B8DEF).copy(alpha = 0.45f),
        mentionDoneFill = Color(0xFF1C1C1C).copy(alpha = 0.06f),
        checkboxDoneFill = Color(0xFF1C1C1C).copy(alpha = 0.10f),
        toolbarChipFill = Color(0xFF5B8DEF).copy(alpha = 0.14f),
        cardFill = Color(0xFF1C1C1C).copy(alpha = 0.05f),
        memberBannerFill = Color(0xFF5B8DEF).copy(alpha = 0.10f),
        blockSelectionFill = Color(0xFF5B8DEF).copy(alpha = 0.14f),
        memberAvatarFill = Color(0xFF5B8DEF).copy(alpha = 0.14f),
        danger = Color(0xFFDC2626),
        dangerFill = Color(0xFFDC2626).copy(alpha = 0.14f),
    )

    private val Dark = TodayColors(
        background = Color(0xFF131416),
        elevatedSurface = Color(0xFF1C1E22),
        label = Color(0xFFF0F2F5),
        secondaryLabel = Color(0xFFA0A6B0),
        tertiaryLabel = Color(0xFF6E747E),
        separator = Color(0xFF272A30),
        accent = Color(0xFF7CC4E8),
        onAccent = Color(0xFF131416),
        mentionFill = Color(0xFF7CC4E8).copy(alpha = 0.12f),
        mentionSelectedFill = Color(0xFF7CC4E8).copy(alpha = 0.26f),
        mentionSelectedStroke = Color(0xFF7CC4E8).copy(alpha = 0.45f),
        mentionDoneFill = Color(0xFFFFFFFF).copy(alpha = 0.06f),
        checkboxDoneFill = Color(0xFFFFFFFF).copy(alpha = 0.10f),
        toolbarChipFill = Color(0xFF7CC4E8).copy(alpha = 0.16f),
        cardFill = Color(0xFFFFFFFF).copy(alpha = 0.07f),
        memberBannerFill = Color(0xFF7CC4E8).copy(alpha = 0.10f),
        blockSelectionFill = Color(0xFF7CC4E8).copy(alpha = 0.14f),
        memberAvatarFill = Color(0xFF7CC4E8).copy(alpha = 0.14f),
        danger = Color(0xFFEF4444),
        dangerFill = Color(0xFFEF4444).copy(alpha = 0.18f),
    )

    @Composable
    fun current(): TodayColors = if (LodyTheme.colors == LodyDarkColors) Dark else Light
}
