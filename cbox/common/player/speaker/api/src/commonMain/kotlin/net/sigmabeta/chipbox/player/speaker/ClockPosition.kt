package net.sigmabeta.chipbox.player.speaker

/**
 * A play head for a sink that has only a clock to go by, such as the browser's `AudioContext`: the
 * position is where a track started, plus the time since its first buffer was reached, up to the end of
 * what was queued. Pure, so that it is tested without a browser.
 */
class ClockPosition {
    private var startSeconds = 0.0
    private var startFrame = 0L
    private var endFrame = 0L
    private var sampleRate = 0
    private var trackId: Long? = null
    private var isReset = true

    /** A buffer of [frames] frames of [trackId], starting at its [frameIndex], was queued at [nowSeconds].
     *  Only one that starts something new, be it the same track over, or that finds the queue dry moves the
     *  reference: the queue is filled faster than it plays. Whether it is dry goes by the clock, since what
     *  the sink reports about it can be late. */
    fun onBuffer(trackId: Long, frameIndex: Long, frames: Int, sampleRate: Int, nowSeconds: Double) {
        val isDry = isReset || nowSeconds >= endSeconds()
        if (isDry || trackId != this.trackId || frameIndex == 0L) {
            startSeconds = if (isDry) nowSeconds else endSeconds()
            startFrame = frameIndex
            this.sampleRate = sampleRate
            isReset = false
        }
        this.trackId = trackId
        endFrame = frameIndex + frames
    }

    private fun frameAt(nowSeconds: Double): Long {
        val elapsedSeconds = (nowSeconds - startSeconds).coerceAtLeast(0.0)
        return minOf(startFrame + (elapsedSeconds * sampleRate).toLong(), endFrame)
    }

    /** When what was queued has played out. */
    private fun endSeconds(): Double = startSeconds + (endFrame - startFrame).toDouble() / sampleRate

    /** What was queued is gone; the next buffer starts anew. The position runs on until then, to the
     *  end of what was queued. */
    fun onFlush() {
        isReset = true
    }

    /** Another clock takes over, and what was queued is gone with the old one, which stood at [lastSeconds].
     *  The position stays where it was until the next buffer. */
    fun onClockReplaced(lastSeconds: Double) {
        startFrame = frameAt(lastSeconds)
        endFrame = startFrame
        isReset = true
    }

    /** Nothing is playing any more: the position is 0 until the next buffer. */
    fun reset() {
        sampleRate = 0
        isReset = true
    }

    fun positionMs(nowSeconds: Double): Long {
        if (sampleRate <= 0) return 0L
        return frameAt(nowSeconds) * MILLIS_PER_SECOND / sampleRate
    }

    private companion object {
        const val MILLIS_PER_SECOND = 1_000L
    }
}
