package app.lody.android.firstrun

import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import app.lody.android.R
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyTheme
import java.text.NumberFormat
import kotlin.math.ceil
import kotlin.math.roundToInt

internal const val BUILD_ART_SECONDS = 9f

private const val SEND = 1.6f
private const val TAP = SEND + 0.62f
private const val FOLLOW_UP = 3.55f
private const val REVEAL = FOLLOW_UP + SEND + 0.08f
private const val RESET = 8.3f
private val counts = listOf(3, 2, 1, 12)
private val doneShare = counts.last().toFloat() / counts.sum()

/** Two requests typed on the phone change the app in its preview: a grid, then a progress bar. */
@Composable
internal fun FirstRunBuildArt(time: FloatState) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val text = rememberStageTextMeasurer()
    val locale = LocalConfiguration.current.locales[0]
    val send = rememberVectorPainter(LodyIcons.Send)
    val finished = rememberVectorPainter(LodyIcons.StateDone)
    val requests = listOf(
        stringResource(R.string.first_run_build_sample_grid),
        stringResource(R.string.first_run_build_sample_progress),
    )
    val names = listOf(
        stringResource(R.string.first_run_build_sample_waiting),
        stringResource(R.string.chat_operation_running),
        stringResource(R.string.chat_queue_paused),
        stringResource(R.string.first_run_connect_sample_done),
    )
    val preview = stringResource(R.string.files_preview)
    val completed = stringResource(R.string.chat_operation_succeeded)
    val requestTexts = remember(text, colors, requests) {
        requests.map { text.measure(it, type.body, colors.textPrimary, maxWidth = 247f, minScale = 0.75f) }
    }
    val nameTexts = remember(text, colors, names) {
        names.map { text.measure(it, type.bodySmall, colors.textSecondary, maxWidth = 80f, minScale = 0.65f) }
    }
    val countTexts = remember(text, colors, locale) {
        val format = NumberFormat.getIntegerInstance(locale)
        counts.map { text.measure(format.format(it), type.title, colors.textPrimary) }
    }
    val previewText = remember(text, colors, preview) { text.measure(preview, type.headline, colors.textPrimary, maxWidth = 140f, minScale = 0.75f) }
    val completedText = remember(text, colors, completed) { text.measure(completed, type.label, colors.textSecondary, maxWidth = 150f, minScale = 0.75f) }
    // Every percentage the bar passes through, so counting up measures no text while it plays.
    val percentTexts = remember(text, colors, locale) {
        val format = NumberFormat.getPercentInstance(locale)
        List((doneShare * 100).roundToInt() + 1) { text.measure(format.format(it / 100.0), type.label, colors.textPrimary) }
    }

    fun DrawScope.viewPicker(clock: FirstRunTimeline, reset: Float) {
        val alpha = clock.arrive(SEND + 0.08f, 0.24f) - reset
        if (alpha <= 0) return
        val press = clock.arrive(TAP - 0.14f, 0.14f) - clock.arrive(TAP, 0.22f)
        val slide = clock.arrive(TAP, 0.28f)
        drawRoundRect(
            colors.fillSecondary, Offset(220 + 32 * slide, 49f), Size(32f, 26f), CornerRadius(13f),
            alpha = alpha,
        )
        for (line in -1..1) {
            val y = 62 + 4.5f * line
            val ink = alpha * (1 - 0.55f * slide)
            drawCircle(colors.textPrimary, 0.9f, Offset(230f, y), ink)
            drawLine(colors.textPrimary, Offset(233.5f, y), Offset(242f, y), 1.4f, StrokeCap.Round, alpha = ink)
        }
        withTransform({ scale(1 - 0.12f * press, 1 - 0.12f * press, Offset(268f, 62f)) }) {
            for (x in listOf(262f, 269.2f)) for (y in listOf(56f, 63.2f)) {
                drawRoundRect(
                    colors.textPrimary, Offset(x, y), Size(4.8f, 4.8f), CornerRadius(1.2f), Stroke(1.3f),
                    alpha = alpha * (0.45f + 0.55f * slide),
                )
            }
        }
    }

    // The left count and the right label pass in separate lanes before each pair stacks.
    fun DrawScope.summary(clock: FirstRunTimeline, top: Float) {
        val morph = FirstRunTimeline(clock.progress(TAP + 0.04f, 0.54f) - clock.progress(RESET, 0.44f))
        val spread = morph.arrive(0f, 0.58f)
        val stack = morph.arrive(0.34f, 0.46f)
        val settle = morph.arrive(0.56f, 0.44f)
        fun rule(y: Float, alpha: Float) = drawRect(colors.borderDefault, Offset(76f, top + y), Size(208f, 0.5f), alpha)
        rule(64f, 1f)
        rule(32f, 1 - spread)
        rule(96f, 1 - spread)
        drawRect(colors.borderDefault, Offset(180f, top + 8), Size(0.5f, 112f), settle)
        for (index in counts.indices) {
            val left = index % 2 == 0
            val listY = 16 + 32f * index
            val gridY = if (index < 2) 19f else 83f
            val nameX = if (left) 0f else 106 * spread + 14 * settle
            val listX = if (counts[index] < 10) 199f else 190f
            val countX = if (left) listX - 109 * spread - 90 * settle else listX + (120 - listX) * settle
            nameTexts[index].draw(this, 76 + nameX, top + listY + (gridY - listY) * stack)
            countTexts[index].draw(this, 76 + countX, top + listY + (gridY + 23 - listY) * stack, scale = 0.64f + 0.36f * settle)
        }
    }

    fun DrawScope.app(clock: FirstRunTimeline, reset: Float) {
        drawRoundRect(colors.iconTertiary, Offset(150f, 28f), Size(60f, 12f), CornerRadius(6f))
        previewText.draw(this, 76f, 62f)
        viewPicker(clock, reset)
        val reveal = clock.arrive(REVEAL, 0.28f) - reset
        val progress = doneShare * clock.arrive(REVEAL + 0.1f, 0.84f)
        completedText.draw(this, 76f, 92f, reveal)
        val percent = percentTexts[(progress * 100).roundToInt()]
        percent.draw(this, 284 - percent.width, 92f, reveal)
        if (reveal > 0) {
            drawRoundRect(colors.borderSubtle, Offset(76f, 104f), Size(208f, 4f), CornerRadius(2f), alpha = reveal)
            drawRoundRect(colors.stateDone, Offset(76f, 104f), Size(208 * progress, 4f), CornerRadius(2f), alpha = reveal)
        }
        summary(clock, top = 84 + 32 * reveal)
    }

    fun DrawScope.prompt(clock: FirstRunTimeline, reset: Float) {
        val second = clock.time >= FOLLOW_UP
        val turn = if (second) FirstRunTimeline(clock.time - FOLLOW_UP) else clock
        val clear = if (second) reset else clock.arrive(FOLLOW_UP - 0.18f, 0.18f)
        val press = turn.arrive(SEND - 0.12f, 0.12f) - turn.arrive(SEND, 0.18f)
        val done = turn.arrive(SEND + 0.12f, 0.16f) - clear
        val bounds = Rect(Offset(22f, 260f), Size(316f, 50f))
        drawRoundRect(colors.bgRaised, bounds.topLeft, bounds.size, CornerRadius(25f))
        val edge = bounds.deflate(0.5f)
        drawRoundRect(colors.borderDefault, edge.topLeft, edge.size, CornerRadius(24.5f), Stroke(1f))
        val index = if (second) 1 else 0
        val typed = ceil(turn.progress(0.2f, 1.02f) * requests[index].length).toInt()
        if (typed > 0) clipRect(right = 40 + requestTexts[index].widthOf(typed)) {
            requestTexts[index].draw(this, 40f, 285f, 1 - clear)
        }
        val center = Offset(313f, 285f)
        val size = 1 - 0.16f * press
        drawCircle(colors.bgInverse, 18 * size, center, 1 - done)
        stageIcon(send, center, 20f, colors.textInverse, alpha = 1 - done, scale = size)
        stageIcon(finished, center, 24f, colors.stateDone, alpha = done, scale = 0.8f + 0.2f * done)
    }

    FirstRunStage {
        val clock = FirstRunTimeline(time.floatValue)
        val reset = clock.arrive(RESET, 0.18f)
        clipRect(right = STAGE_WIDTH, bottom = STAGE_HEIGHT) {
            firstRunDeviceCasing(Rect(Offset(48f, 12f), Size(264f, 420f)), radius = 46f, depth = 0f, colors)
            app(clock, reset)
            // The phone continues below the stage; cover it with the page instead of masking a layer.
            drawRect(
                Brush.verticalGradient(listOf(colors.bgBase.copy(alpha = 0f), colors.bgBase), startY = 311.5f, endY = 349f),
                Offset(0f, 311.5f), Size(STAGE_WIDTH, STAGE_HEIGHT - 311.5f),
            )
        }
        prompt(clock, reset)
    }
}
