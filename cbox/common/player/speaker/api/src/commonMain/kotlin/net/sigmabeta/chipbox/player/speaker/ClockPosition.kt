package net.sigmabeta.chipbox.player.speaker

/**
 * A play head for a sink that has only a clock to go by, such as the browser's `AudioContext`: the
 * position is where a track was when its first buffer arrived, plus the time since. Pure, so that it is
 * tested without a browser.
 */
class ClockPosition {
    private var startSeconds = 0.0
    private var startFrame = 0L
    private var sampleRate = 0
    private var trackId: Long? = null
    private var isReset = true

    /** A buffer of [trackId], starting at its [frameIndex], was queued at [nowSeconds]. Only one that
     *  starts something new, be it the same track over, moves the reference: the queue is filled faster
     *  than it plays. */
    fun onBuffer(trackId: Long, frameIndex: Long, sampleRate: Int, nowSeconds: Double) {
        if (isReset || trackId != this.trackId || frameIndex == 0L) {
            startSeconds = nowSeconds
            startFrame = frameIndex
            this.sampleRate = sampleRate
            isReset = false
        }
        this.trackId = trackId
    }

    /** What was queued is gone; the next buffer starts anew. The position runs on until then. */
    fun onFlush() {
        isReset = true
    }

    /** Nothing is playing any more: the position is 0 until the next buffer. */
    fun reset() {
        sampleRate = 0
        isReset = true
    }

    fun positionMs(nowSeconds: Double): Long {
        if (sampleRate <= 0) return 0L
        val elapsedSeconds = (nowSeconds - startSeconds).coerceAtLeast(0.0)
        return (startFrame + (elapsedSeconds * sampleRate).toLong()) * MILLIS_PER_SECOND / sampleRate
    }

    private companion object {
        const val MILLIS_PER_SECOND = 1_000L
    }
}
