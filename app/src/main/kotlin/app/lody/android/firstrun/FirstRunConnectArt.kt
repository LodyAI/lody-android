package app.lody.android.firstrun

import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import app.lody.android.R
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyTheme
import kotlin.math.max
import kotlin.math.min

internal const val CONNECT_ART_SECONDS = 7.2f

private const val LOG_START = 1.82f
private const val STEP = 0.68f
private const val REPLY_START = LOG_START + 3 * STEP + 0.28f
private const val TRAVEL = 0.9f
private const val RESET = 6.55f

/** Shears the whole picture around its centre, screens included. */
private val projection = Matrix().apply { this[0, 1] = -0.17f; this[3, 1] = 30.6f }

// The deck is flattened before stroking, so its receding edges keep the same line weight.
private val deck = Matrix().apply { this[1, 0] = 0.375f; this[1, 1] = 0.4f; this[3, 0] = 77f; this[3, 1] = 187f }

private fun onDeck(build: Path.() -> Unit) = Path().apply { build(); transform(deck) }

private val keys = onDeck {
    for (row in 0 until 5) {
        var x = 17f
        val stagger = row * 2f
        val widths = if (row == 4) listOf(18f, 18f, 18f, 72f, 18f, 18f, 18f)
        else listOf(15 + stagger) + List(10) { 15f } + (15 - stagger)
        for (width in widths) {
            val y = 12f + row * 14
            addRoundRect(RoundRect(x + 1, y, x + width - 1, y + 12, CornerRadius(2f)))
            x += width
        }
    }
}
private val deckEdge = onDeck { addRoundRect(RoundRect(0f, 0f, 214f, 144f, CornerRadius(10f))) }
private val trackpad = onDeck { addRoundRect(RoundRect(68f, 89f, 146f, 135f, CornerRadius(4f))) }
private val deckRim = Path().apply {
    moveTo(77f, 192f)
    lineTo(127f, 245f)
    quadraticTo(131f, 249f, 141f, 249f)
    lineTo(334f, 249f)
    quadraticTo(342f, 249f, 342f, 242f)
}
private val wire = Path().apply {
    moveTo(129f, 284f)
    lineTo(239f, 284f)
    quadraticTo(269f, 284f, 251f, 265f)
    lineTo(245f, 259f)
}
private val wireMeasure = PathMeasure().apply { setPath(wire, false) }
private val wireDash = Stroke(1f, cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f, 4f)))

/** The phone sends a task to the computer, which works through it and answers. */
@Composable
internal fun FirstRunConnectArt(time: FloatState) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val text = rememberStageTextMeasurer()
    val jellyfish = painterResource(R.drawable.lody_agent_sorbet)
    val running = rememberVectorPainter(LodyIcons.StateRunning)
    val check = rememberVectorPainter(LodyIcons.Check)
    val finished = rememberVectorPainter(LodyIcons.StateDone)
    val send = rememberVectorPainter(LodyIcons.Send)
    val task = stringResource(R.string.first_run_connect_sample_task)
    val steps = listOf(
        stringResource(R.string.first_run_connect_sample_reading),
        stringResource(R.string.first_run_connect_sample_edited),
        stringResource(R.string.first_run_connect_sample_tests),
    )
    val working = stringResource(R.string.first_run_connect_sample_working)
    val done = stringResource(R.string.first_run_connect_sample_done)
    val brandText = remember(text, colors) { text.measure("Lody", type.headline, colors.textPrimary) }
    val titleText = remember(text, colors, task) {
        text.measure(task, type.label, colors.textPrimary, maxWidth = 150 - 41 - brandText.width, minScale = 0.7f)
    }
    val bubbleText = remember(text, colors, task) {
        text.measure(task, type.label, colors.textPrimary, maxWidth = 64f, minScale = 0.8f, maxLines = 2)
    }
    val stepTexts = remember(text, colors, steps) {
        steps.map { text.measure(it, type.bodySmall, colors.textSecondary, maxWidth = 128f, minScale = 0.75f) }
    }
    val statusTexts = remember(text, colors, working, done) {
        listOf(working, done).map { text.measure(it, type.bodySmall, colors.textSecondary, maxWidth = 86f, minScale = 0.65f) }
    }

    fun DrawScope.laptop(clock: FirstRunTimeline) {
        drawPath(deckRim, colors.iconSecondary, style = Stroke(1f))
        drawPath(deckEdge, colors.iconTertiary, style = Stroke(1f))
        drawPath(keys, colors.borderDefault, alpha = 0.8f, style = Stroke(1f))
        drawPath(trackpad, colors.borderStrong, style = Stroke(1f))
        firstRunDeviceCasing(Rect(Offset(77f, 41f), Size(214f, 146f)), radius = 11f, depth = 2.5f, colors)

        val idle = 1 - clock.arrive(1.4f, 0.48f) + clock.arrive(RESET, 0.45f)
        val session = clock.arrive(1.68f, 0.2f) - clock.arrive(6.39f, 0.16f)
        val brandWidth = 24 + brandText.width
        withTransform({
            translate(127 + brandWidth / 2 + 25 * idle, 76 + 36 * idle)
            scale(1 + 0.42f * idle, 1 + 0.42f * idle, Offset.Zero)
        }) {
            stageIcon(jellyfish, Offset(10 - brandWidth / 2, 0f), 19.7f, colors.textPrimary, height = 22f)
            brandText.draw(this, 24 - brandWidth / 2, 0f)
        }
        if (session > 0) {
            drawRect(colors.borderStrong, Offset(135 + brandWidth, 69f), Size(1f, 14f), alpha = session)
            titleText.draw(this, 144 + brandWidth, 76f, session)
        }
        stepTexts.forEachIndexed { index, line ->
            val start = LOG_START + index * STEP
            val show = clock.arrive(start) * session
            val complete = clock.arrive(start + STEP, 0.22f)
            val y = 105 + 24f * index + (1 - show) * 7
            stageIcon(running, Offset(135f, y), 16f, colors.stateRunning, alpha = show * (1 - complete), rotation = clock.time * 300)
            stageIcon(check, Offset(135f, y), 16f, colors.stateDone, alpha = show * complete)
            line.draw(this, 149f, y, show)
        }
    }

    fun DrawScope.phone(clock: FirstRunTimeline) {
        firstRunDeviceCasing(Rect(Offset(20f, 128f), Size(98f, 182f)), radius = 20f, depth = 5f, colors)
        drawRoundRect(colors.iconTertiary, Offset(58f, 138f), Size(22f, 5f), CornerRadius(2.5f))
        drawRoundRect(colors.borderStrong, Offset(53f, 297f), Size(32f, 2f), CornerRadius(1f))

        val reset = clock.arrive(RESET, 0.45f)
        val lift = clock.arrive(0.08f, 0.65f)
        val sent = clock.arrive(0.65f, 0.25f) - reset
        val answered = clock.arrive(REPLY_START + TRAVEL) - reset
        val bubble = lift * (1 - reset)
        withTransform({
            translate(69f, 190 + (1 - lift) * 12)
            scale(0.86f + 0.14f * lift, 0.86f + 0.14f * lift, Offset.Zero)
        }) {
            val size = Size(bubbleText.width + 16, bubbleText.height + 14)
            drawRoundRect(
                colors.fillSecondary, Offset(-size.width / 2, -size.height / 2), size,
                CornerRadius(size.height / 2), alpha = bubble,
            )
            bubbleText.draw(this, -bubbleText.width / 2, 0f, bubble)
        }
        val center = Offset(69f, 233f)
        stageIcon(send, center - Offset(0f, 10 * sent), 24f, colors.textPrimary, alpha = 1 - sent)
        stageIcon(running, center, 24f, colors.stateRunning, alpha = sent - answered, rotation = clock.time * 300)
        stageIcon(finished, center, 24f, colors.stateDone, alpha = answered, scale = 0.8f + 0.2f * answered)
        val status = statusTexts[if (answered > 0.5f) 1 else 0]
        status.draw(this, 69 - status.width / 2, 262f, sent)
    }

    fun DrawScope.signal(clock: FirstRunTimeline) {
        drawPath(wire, colors.iconTertiary, style = wireDash)
        val back = clock.time >= REPLY_START
        val travel = clock.progress(if (back) REPLY_START else 0.56f, TRAVEL)
        if (travel <= 0 || travel >= 1) return
        val at = wireMeasure.length * if (back) 1 - travel else travel
        val ink: Color = if (back) colors.stateDone else colors.stateRunning
        val alpha = min(1f, 8 * min(travel, 1 - travel))
        val lit = Path()
        if (back) wireMeasure.getSegment(at, wireMeasure.length, lit) else wireMeasure.getSegment(0f, max(at, 0.01f), lit)
        drawPath(lit, ink, alpha, Stroke(1f))
        drawCircle(ink, 4f, wireMeasure.getPosition(at), alpha)
    }

    FirstRunStage {
        val clock = FirstRunTimeline(time.floatValue)
        withTransform({ transform(projection) }) {
            laptop(clock)
            phone(clock)
            signal(clock)
        }
    }
}
