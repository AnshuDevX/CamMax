package com.anshuabhya.cammax.recording

enum class Stage { PHOTO, CHECKING, READY, STARTING, RECORDING, PAUSED, SAVING }

fun Stage.allows(next: Stage) = when (this) {
    Stage.PHOTO -> next == Stage.CHECKING
    Stage.CHECKING -> next == Stage.READY || next == Stage.SAVING
    Stage.READY -> next == Stage.STARTING || next == Stage.SAVING
    Stage.STARTING -> next == Stage.RECORDING || next == Stage.SAVING
    Stage.RECORDING -> next == Stage.PAUSED || next == Stage.SAVING
    Stage.PAUSED -> next == Stage.RECORDING || next == Stage.SAVING
    Stage.SAVING -> next == Stage.PHOTO
}

fun rotationHint(sensor: Int, display: Int, front: Boolean) =
    (sensor + (if (front) display else -display) + 360) % 360

fun rateFits(minDurationNs: Long, fps: Int) =
    minDurationNs > 0 && fps > 0 && minDurationNs <= (1_000_000_000L + fps - 1) / fps

// Only the muxer thread mutates the timeline. Input is monotonic microseconds for both tracks.
// End the gap at the first decodable video sample so resume cannot start on a dependent frame.
class Timeline(private val start: Long, private val speed: Double = 1.0) {
    private var gapStart = -1L
    private var removed = 0L
    private var floor = start
    private val last = longArrayOf(-1,-1)
    var waitingKey = true
        private set
    fun pause(now: Long) { if (gapStart < 0) gapStart = now }
    fun resume() { waitingKey = true }
    fun stamp(source: Long, video: Boolean, key: Boolean = false): Long? {
        if (source < floor) return null
        if (waitingKey) {
            if (!video || !key || (gapStart >= 0 && source < gapStart)) return null
            if (gapStart >= 0) removed += source-gapStart else removed = source-start
            floor = source
            gapStart = -1
            waitingKey = false
        } else if (gapStart >= 0) return null
        val i = if (video) 1 else 0
        val result = maxOf(last[i]+1, ((source-start-removed)*speed).toLong())
        last[i] = result
        return result
    }
}

enum class RouteDecision { ACCEPT, WAIT, FALLBACK, STOP }
fun routeDecision(wanted: Int?, actual: Int?, expired: Boolean, fallback: Boolean): RouteDecision = when {
    actual != null && (wanted == null || actual == wanted) -> RouteDecision.ACCEPT
    !expired -> RouteDecision.WAIT
    fallback && wanted != null -> RouteDecision.FALLBACK
    else -> RouteDecision.STOP
}
