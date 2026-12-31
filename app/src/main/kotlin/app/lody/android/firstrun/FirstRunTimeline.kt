package app.lody.android.firstrun

/** A single playhead drives an illustration, including the status of both devices. */
@JvmInline
internal value class FirstRunTimeline(val time: Float) {
    fun progress(start: Float, duration: Float): Float = ((time - start) / duration).coerceIn(0f, 1f)

    fun arrive(start: Float, duration: Float = 0.42f): Float {
        val remaining = 1 - progress(start, duration)
        return 1 - remaining * remaining * remaining
    }
}
