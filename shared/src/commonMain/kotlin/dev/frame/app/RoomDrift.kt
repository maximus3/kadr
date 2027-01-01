package dev.frame.app

import kotlin.math.abs

// Compare wall-clock seconds: a 15 ms media gap at 1.5x is 10 ms of playback.
// A single delayed response must not trigger a player seek.
class RoomDrift(private val online: Boolean) {
    private var streak = 0
    private val tolerance = if (online) 0.060 else 0.010
    private val required = if (online) 3 else 2

    fun reset() { streak = 0 }

    fun confirmed(gap: Double, rate: Double): Boolean {
        if (rate <= 0 || !gap.isFinite() || abs(gap) <= tolerance * rate) {
            reset()
            return false
        }
        val direction = if (gap > 0) 1 else -1
        if (streak * direction < 0) reset()
        streak = (streak + direction).coerceIn(-required, required)
        return abs(streak) == required
    }
}
