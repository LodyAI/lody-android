package app.lody.android.firstrun

import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import app.lody.android.designsystem.lodyAnimationsEnabled

/** Halves a 120 Hz display to 60 updates a second and leaves 60 and 90 Hz alone. */
private const val MIN_FRAME_SECONDS = 0.01f

/**
 * An illustration's playhead in seconds. It holds its place while not [playing] and starts over with
 * a new [run]. Read it only while drawing, so a tick redraws without recomposing or laying out.
 */
@Composable
internal fun rememberFirstRunTime(duration: Float, playing: Boolean, run: Int): FloatState {
    val animates = remember { lodyAnimationsEnabled() }
    val time = remember(run) { mutableFloatStateOf(if (animates) 0f else duration - 1) }
    LaunchedEffect(time, playing) {
        if (!playing || !animates) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) withFrameNanos { now ->
            val step = (now - last) / 1_000_000_000f
            if (step >= MIN_FRAME_SECONDS) {
                time.floatValue = (time.floatValue + step) % duration
                last = now
            }
        }
    }
    return time
}
