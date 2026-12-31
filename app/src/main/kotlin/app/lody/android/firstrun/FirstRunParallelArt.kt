package app.lody.android.firstrun

import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import app.lody.android.R
import app.lody.android.designsystem.LodyIcons
import app.lody.android.designsystem.LodyTheme
import app.lody.android.home.AgentLogo
import app.lody.android.home.AgentLogoDrawables
import kotlin.math.abs

internal const val PARALLEL_ART_SECONDS = 16f

/** [finish] is where on the stage the task completes, so one can finish before the one above it. */
private class FleetTask(val agent: String, val task: Int, val machine: Int, val finish: Float)

// The first task already finished on the phone, on the page before this one.
private val fleet = listOf(
    FleetTask("codex", R.string.first_run_connect_sample_task, R.string.first_run_parallel_machine_office, 0.1f),
    FleetTask("claude", R.string.first_run_parallel_sample_export, R.string.first_run_parallel_machine_office, -0.92f),
    FleetTask("cursor", R.string.first_run_parallel_sample_search, R.string.first_run_parallel_machine_home, 0.76f),
    FleetTask("gemini", R.string.first_run_parallel_sample_translate, R.string.first_run_parallel_machine_server, 0.2f),
    FleetTask("opencode", R.string.first_run_parallel_sample_docs, R.string.first_run_parallel_machine_server, 0.5f),
    FleetTask("github-copilot-cli", R.string.first_run_parallel_sample_upgrade, R.string.first_run_parallel_machine_office, -0.72f),
    FleetTask("kimi", R.string.first_run_parallel_sample_notes, R.string.first_run_parallel_machine_home, 0.78f),
    FleetTask("grok", R.string.first_run_parallel_sample_flags, R.string.first_run_parallel_machine_server, -0.3f),
)

/** A slow roll of agents, each finishing its own task on one of several computers. */
@Composable
internal fun FirstRunParallelArt(time: FloatState) {
    val colors = LodyTheme.colors
    val type = LodyTheme.typography
    val text = rememberStageTextMeasurer()
    val running = rememberVectorPainter(LodyIcons.StateRunning)
    val finished = rememberVectorPainter(LodyIcons.StateDone)
    val rows = fleet.map { item ->
        val mark: Painter = painterResource(AgentLogoDrawables.getValue(item.agent))
        val title = stringResource(item.task)
        val detail = "${AgentLogo.displayName(null, item.agent)} · ${stringResource(item.machine)}"
        val texts = remember(text, colors, title, detail) {
            text.measure(title, type.headline, colors.textPrimary, maxWidth = 177f, minScale = 0.75f) to
                text.measure(detail, type.bodySmall, colors.textSecondary, maxWidth = 177f, minScale = 0.75f)
        }
        mark to texts
    }
    FirstRunStage {
        val now = time.floatValue
        rows.forEachIndexed { index, (mark, texts) ->
            // Wrap beyond the stage so no two rows cross as the loop restarts.
            val place = (index + rows.size + 3.5f - now / 2).mod(rows.size.toFloat()) - 4
            if (abs(place) >= 2.25f) return@forEachIndexed
            val linear = ((2.25f - abs(place)) / 1.5f).coerceAtMost(1f)
            val fade = linear * linear * (3 - 2 * linear)
            val done = ((fleet[index].finish - place) * 9).coerceIn(0f, 1f)
            val y = STAGE_HEIGHT / 2 + 76 * place
            stageIcon(mark, Offset(56f, y), 34f, colors.textPrimary, alpha = fade)
            texts.first.draw(this, 89f, y - 11, fade)
            texts.second.draw(this, 89f, y + 12, fade)
            val status = Offset(309.5f, y)
            stageIcon(running, status, 23f, colors.stateRunning, alpha = fade * (1 - done), rotation = 300 * now + 40 * index)
            stageIcon(finished, status, 23f, colors.stateDone, alpha = fade * done, scale = 0.7f + 0.3f * done)
        }
    }
}
