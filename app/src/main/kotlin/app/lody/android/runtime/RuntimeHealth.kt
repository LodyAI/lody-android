package app.lody.android.runtime

/**
 * Monotonic-clock watchdog, matching the Swift RuntimeHealth timing contract plus a strictly
 * bounded per-stream grace window while cold repo bootstrap runs synchronous WASM import and
 * initial catalog projection.
 */
internal class RuntimeHealth {
    companion object {
        const val STARTUP_DEADLINE_MS = 20_000L
        const val HEARTBEAT_DEADLINE_MS = 8_000L
        /** Bounded per-stream grace while cold repo bootstrap runs synchronous WASM Flock.importFile and initial catalog projection. */
        const val BOOTSTRAP_DEADLINE_MS = 90_000L
    }

    private sealed interface ActivePhase {
        val lastAck: Long
        data class Starting(override val lastAck: Long) : ActivePhase
        data class Ready(override val lastAck: Long) : ActivePhase
        /** Non-empty map of stream key to monotonic expiry; each stream expires independently. */
        data class Bootstrapping(override val lastAck: Long, val streams: Map<String, Long>) : ActivePhase
    }

    private sealed interface State {
        data object Idle : State
        data class Active(val phase: ActivePhase) : State
        data class Suspended(val suspendedAt: Long, val previous: ActivePhase?) : State
    }

    private var state: State = State.Idle
    private val restarts = ArrayDeque<Long>()

    fun started(now: Long) {
        state = when (val current = state) {
            is State.Suspended -> current.copy(previous = ActivePhase.Starting(now))
            else -> State.Active(ActivePhase.Starting(now))
        }
    }

    fun acknowledged(now: Long) {
        state = updatePhase(state) { phase ->
            when (phase) {
                is ActivePhase.Bootstrapping -> {
                    val live = phase.streams.filterValues { now < it }
                    if (live.isEmpty()) ActivePhase.Ready(now) else phase.copy(lastAck = now, streams = live)
                }
                else -> ActivePhase.Ready(now)
            }
        }
    }

    /**
     * Records a bounded bootstrap grace window for [stream]. An already-active entry for [stream]
     * keeps its original expiry so a flapping stream cannot slide the watchdog indefinitely.
     */
    fun beginBootstrap(stream: String, now: Long, budgetMs: Long = BOOTSTRAP_DEADLINE_MS) {
        val expiry = now + budgetMs
        state = updatePhase(state) { phase ->
            when (phase) {
                is ActivePhase.Bootstrapping -> {
                    val live = phase.streams.filterValues { now < it }
                    val updated = if (stream in live) live else live + (stream to expiry)
                    phase.copy(streams = updated)
                }
                is ActivePhase.Ready -> ActivePhase.Bootstrapping(phase.lastAck, mapOf(stream to expiry))
                is ActivePhase.Starting -> phase
                null -> ActivePhase.Bootstrapping(now, mapOf(stream to expiry))
            }
        }
    }

    fun endBootstrap(stream: String) {
        state = updatePhase(state) { phase ->
            if (phase is ActivePhase.Bootstrapping) {
                val remaining = phase.streams - stream
                if (remaining.isEmpty()) ActivePhase.Ready(phase.lastAck) else phase.copy(streams = remaining)
            } else {
                phase
            }
        }
    }

    fun clearBootstrap() {
        state = updatePhase(state) { phase ->
            if (phase is ActivePhase.Bootstrapping) ActivePhase.Ready(phase.lastAck) else phase
        }
    }

    fun suspend(now: Long) {
        when (val current = state) {
            is State.Suspended -> Unit
            is State.Active -> state = State.Suspended(suspendedAt = now, previous = current.phase)
            State.Idle -> state = State.Suspended(suspendedAt = now, previous = null)
        }
    }

    fun resume(now: Long) {
        val current = state as? State.Suspended ?: return
        val paused = (now - current.suspendedAt).coerceAtLeast(0L)
        state = when (val prev = current.previous) {
            null -> State.Idle
            is ActivePhase.Starting -> State.Active(ActivePhase.Starting(now))
            is ActivePhase.Ready -> State.Active(ActivePhase.Ready(now))
            is ActivePhase.Bootstrapping -> {
                val shifted = prev.streams.mapValues { (_, expiry) -> expiry + paused }.filterValues { now < it }
                State.Active(if (shifted.isEmpty()) ActivePhase.Ready(now) else ActivePhase.Bootstrapping(now, shifted))
            }
        }
    }

    fun needsPing(now: Long, intervalMs: Long = 4_000L): Boolean {
        val phase = (state as? State.Active)?.phase ?: return false
        return phase !is ActivePhase.Starting && now - phase.lastAck >= intervalMs
    }

    fun millisUntilPing(now: Long, intervalMs: Long = 4_000L): Long {
        val phase = (state as? State.Active)?.phase ?: return intervalMs
        return if (phase is ActivePhase.Starting) intervalMs else (phase.lastAck + intervalMs - now).coerceAtLeast(0L)
    }

    fun timedOut(now: Long): Boolean {
        val phase = (state as? State.Active)?.phase ?: return false
        return when (phase) {
            is ActivePhase.Starting -> now - phase.lastAck >= STARTUP_DEADLINE_MS
            is ActivePhase.Ready -> now - phase.lastAck >= HEARTBEAT_DEADLINE_MS
            is ActivePhase.Bootstrapping -> {
                if (phase.streams.values.any { now < it }) false
                else now - phase.lastAck >= HEARTBEAT_DEADLINE_MS
            }
        }
    }

    fun allowRestart(now: Long): Boolean {
        while (restarts.isNotEmpty() && now - restarts.first() >= 60000) restarts.removeFirst()
        if (restarts.size >= 3) return false
        restarts.addLast(now)
        return true
    }

    fun resetRestarts() {
        restarts.clear()
    }

    private inline fun updatePhase(current: State, transform: (ActivePhase?) -> ActivePhase?): State = when (current) {
        State.Idle -> transform(null)?.let { State.Active(it) } ?: State.Idle
        is State.Active -> transform(current.phase)?.let { State.Active(it) } ?: State.Idle
        is State.Suspended -> current.copy(previous = transform(current.previous))
    }
}
