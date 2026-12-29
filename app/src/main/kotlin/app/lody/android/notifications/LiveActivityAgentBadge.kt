package app.lody.android.notifications

import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.Typeface
import app.lody.android.R

/**
 * Renders the rounded 22×18 dp Agent badge with an opaque brand/slate background
 * and centered white 12×12 dp vector mark (or bold fallback monogram) so it stays
 * legible on both light and dark system notification surfaces.
 */
internal fun renderAgentBadgeBitmap(context: Context, rawKind: String, fallbackText: String): Bitmap {
    val density = context.resources.displayMetrics.density.coerceAtLeast(2f)
    val widthPx = (22f * density).toInt().coerceAtLeast(1)
    val heightPx = (18f * density).toInt().coerceAtLeast(1)
    val radiusPx = 5f * density
    val kind = ConversationActivityPolicy.normalizeAgentLogoKind(rawKind)

    val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)

    val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = agentBadgeBackgroundColor(kind)
        style = Paint.Style.FILL
    }
    canvas.drawRoundRect(RectF(0f, 0f, widthPx.toFloat(), heightPx.toFloat()), radiusPx, radiusPx, bgPaint)

    val drawableRes = agentBadgeDrawableRes(kind)
    if (drawableRes != null) {
        val drawable = try {
            context.getDrawable(drawableRes)?.mutate()
        } catch (_: Resources.NotFoundException) {
            // Framework vector inflation can fail for an individual mark. Keep the card usable.
            null
        }
        if (drawable != null) {
            val iconSize = (12f * density).toInt().coerceAtLeast(1)
            val left = (widthPx - iconSize) / 2
            val top = (heightPx - iconSize) / 2
            drawable.setBounds(left, top, left + iconSize, top + iconSize)
            drawable.colorFilter = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
            drawable.draw(canvas)
            return bitmap
        }
    }

    val label = if (kind == "mimo") "mi" else fallbackText.trim().ifEmpty { "AI" }.take(2).uppercase()
    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = (if (kind == "mimo") 9f else 9.5f) * density
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    val metrics = textPaint.fontMetrics
    val baseline = heightPx / 2f - (metrics.ascent + metrics.descent) / 2f
    canvas.drawText(label, widthPx / 2f, baseline, textPaint)
    return bitmap
}

internal fun agentBadgeBackgroundColor(kind: String): Int = when (kind) {
    "codex" -> 0xFF1C2624.toInt()
    "claude" -> 0xFFD16E40.toInt()
    "deepseek" -> 0xFF2966E6.toInt()
    "mimo" -> 0xFFFF6B00.toInt()
    "minimax" -> 0xFF3338E0.toInt()
    else -> 0xFF262A33.toInt()
}

private fun agentBadgeDrawableRes(kind: String): Int? = when (kind) {
    "codex" -> R.drawable.lody_agent_codex
    "claude" -> R.drawable.lody_agent_claude
    "kimi" -> R.drawable.lody_agent_kimi
    "deepseek" -> R.drawable.lody_agent_deepseek
    "antigravity" -> R.drawable.lody_agent_antigravity_acp
    "devin" -> R.drawable.lody_agent_devin
    "grok" -> R.drawable.lody_agent_grok
    "pi" -> R.drawable.lody_agent_pi_acp
    "bub" -> R.drawable.lody_agent_bub
    "dimcode" -> R.drawable.lody_agent_dimcode
    "glm" -> R.drawable.lody_agent_glm
    "minimax" -> R.drawable.lody_agent_minimax
    "cursor" -> R.drawable.lody_agent_cursor
    "gemini" -> R.drawable.lody_agent_gemini
    "sorbet" -> R.drawable.ic_lody_agent
    else -> null
}
