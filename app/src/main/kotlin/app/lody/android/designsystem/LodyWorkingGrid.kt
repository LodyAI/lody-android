// Hand-written runtime component. iOS counterpart: runtime/ios/LodyWorkingGrid.swift.

package app.lody.android.designsystem

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import java.util.WeakHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos

private const val PERIOD_MS = 1600
private const val FRAME_INTERVAL_MS = 50L
private const val GAP = 0.18f
private const val CORNER = 0.4f
private const val STEP = 0.12f

/**
 * Shares one 20 Hz phase ticker across all mounted [LodyWorkingGrid] instances on the same
 * Compose [MonotonicFrameClock]. Reading [phase] inside [Canvas] keeps ticks draw-only (zero
 * recompositions) and pauses automatically when the host frame clock stops.
 */
internal object WorkingGridClock {
    internal class Channel {
        val phase = mutableFloatStateOf(0f)
        val scopes = mutableListOf<CoroutineScope>()
        var ownerScope: CoroutineScope? = null
        var job: Job? = null
    }

    private val channels = WeakHashMap<MonotonicFrameClock, Channel>()

    @Composable
    fun rememberPhase(): FloatState {
        val scope = rememberCoroutineScope()
        val clock = scope.coroutineContext[MonotonicFrameClock]
        val channel = remember(clock) {
            if (clock == null) Channel()
            else synchronized(channels) { channels.getOrPut(clock) { Channel() } }
        }
        DisposableEffect(channel, scope) {
            acquire(channel, scope)
            onDispose { release(channel, scope) }
        }
        return channel.phase
    }

    internal fun acquire(channel: Channel, scope: CoroutineScope) {
        synchronized(channels) {
            if (scope !in channel.scopes) channel.scopes += scope
            if (channel.job?.isActive != true) {
                startLocked(channel, scope)
            }
        }
    }

    internal fun release(channel: Channel, scope: CoroutineScope) {
        synchronized(channels) {
            channel.scopes.remove(scope)
            if (channel.scopes.isEmpty()) {
                channel.job?.cancel()
                channel.job = null
                channel.ownerScope = null
            } else if (channel.ownerScope === scope || channel.job?.isActive != true) {
                // Hand off the shared ticker when its host row scrolls off-screen and is disposed.
                channel.job?.cancel()
                val next = channel.scopes.firstOrNull { it.isActive }
                if (next != null) {
                    startLocked(channel, next)
                } else {
                    channel.job = null
                    channel.ownerScope = null
                }
            }
        }
    }

    private fun startLocked(channel: Channel, scope: CoroutineScope) {
        channel.ownerScope = scope
        channel.job = scope.launch {
            while (isActive) {
                // Read Compose's frame clock so updates pause when the host is stopped.
                // Absolute time keeps separately mounted rows on the same 20 Hz cadence;
                // delayed frames skip ahead rather than replaying missed animation steps.
                val frameMillis = withFrameMillis { it }
                channel.phase.floatValue = (frameMillis % PERIOD_MS).toFloat() / PERIOD_MS
                delay(FRAME_INTERVAL_MS - frameMillis % FRAME_INTERVAL_MS)
            }
        }
    }
}

/**
 * The web "working" mark (`ui/working-grid.tsx`): a 3×3 grid of rounded tiles rising and
 * sinking in a diagonal wave. Geometry follows the web defaults: tile gap 0.18 and corner
 * radius 0.4 of a tile edge, scale 0.9 → 0.3, opacity 1 → 0.25.
 */
@Composable
fun LodyWorkingGrid(modifier: Modifier = Modifier, size: Dp = LodyIconSize.xs, color: Color = LodyTheme.colors.accentDefault) {
    val phase = WorkingGridClock.rememberPhase()
    Canvas(modifier.size(size)) {
        val time = phase.floatValue
        val tile = this.size.width / (3 + 2 * GAP)
        for (row in 0 until 3) {
            for (column in 0 until 3) {
                val height = 0.5f + 0.5f * cos(2 * PI.toFloat() * (time - (row + column) * STEP))
                val edge = tile * (0.3f + 0.6f * height)
                val centerX = column * tile * (1 + GAP) + tile / 2
                val centerY = row * tile * (1 + GAP) + tile / 2
                drawRoundRect(
                    color = color,
                    topLeft = Offset(centerX - edge / 2, centerY - edge / 2),
                    size = Size(edge, edge),
                    cornerRadius = CornerRadius(edge * CORNER),
                    alpha = 0.25f + 0.75f * height,
                )
            }
        }
    }
}
