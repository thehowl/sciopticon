package org.siloserver.silo.domain.player

/** Two consecutive five-second intervals losing at least a fifth of frames
 * after startup. Count media time; the player resets on a pause, stall or seek.
 * High-frame-rate sources can deliberately skip frames on a 60 Hz display. */
class VideoFrameDrops {
    private var startMs: Long? = null
    private var baseline: Int? = null
    private var previousSlow = false

    fun reset() {
        startMs = null
        baseline = null
        previousSlow = false
    }

    fun sample(positionMs: Long, fps: Double?, dropped: Int?): Boolean {
        if (fps == null || fps !in 1.0..60.0 || dropped == null || dropped < 0) {
            reset()
            return false
        }
        val start = startMs
        if (start == null || positionMs < start) {
            reset()
            startMs = positionMs
            return false
        }
        val elapsed = positionMs - start
        if (elapsed < 5_000) return false
        val first = baseline
        val slow = first != null && dropped - first >= fps * elapsed / 5_000
        val sustained = previousSlow && slow
        startMs = positionMs
        baseline = dropped
        previousSlow = slow
        return sustained
    }
}
