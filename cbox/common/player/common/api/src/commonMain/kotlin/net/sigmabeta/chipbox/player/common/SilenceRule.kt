package net.sigmabeta.chipbox.player.common

/**
 * The one shared answer for a track whose leading silence reached [STALL_TIMEOUT_MS] without an
 * audible frame. Kept beside [SilenceTracker] so the cache writer, generator and host-bench all
 * report the exact same error text.
 */
val NO_AUDIO_ERROR_MESSAGE: String =
    "Track produced no audio within the first ${STALL_TIMEOUT_MS / MILLIS_PER_SECOND_LONG} seconds."

private const val MILLIS_PER_SECOND_LONG = 1_000L

/**
 * Verdict for one buffer fed to [SilenceTracker].
 *
 * [pendingSilentFrames] counts the whole silent buffers fed since the last audible buffer: the
 * frames a caller holding silent buffers back has not emitted yet. It excludes the silent tail of
 * the last audible buffer and the silent prefix of the current one, which the caller emits as
 * part of those buffers (both still count toward the timeout).
 */
sealed interface SilenceDecision {
    val pendingSilentFrames: Long

    /** The buffer contains audible audio and the silent run before it stayed under the timeout. */
    data class Audible(override val pendingSilentFrames: Long) : SilenceDecision

    /** The whole buffer is silent and the run is still shorter than the timeout. */
    data class KeepPending(override val pendingSilentFrames: Long) : SilenceDecision

    /** The timeout passed before any audible frame: the track has no audio. */
    data class NoAudio(override val pendingSilentFrames: Long) : SilenceDecision

    /**
     * The timeout passed after audio had started. [runStartFrame] is the absolute frame (counted
     * over everything fed) where the silent run began, just past the last audible frame. The
     * track ends after the last audible buffer: a caller that drops whole held silent buffers
     * keeps the last audible buffer whole, so up to one buffer of the run remains.
     */
    data class Ended(
        override val pendingSilentFrames: Long,
        val runStartFrame: Long,
    ) : SilenceDecision
}

/**
 * The shared silence rule: [STALL_TIMEOUT_MS] of continuous digital silence means the track has
 * no more audio.
 *
 * Feed each buffer (up to `frameCount` frames) to [onBuffer]. The tracker measures the true
 * continuous silent run, frame by frame: the silent tail after an audible buffer's last audible
 * frame, every whole silent buffer after it and the silent prefix of the next audible buffer all
 * count. Verdicts therefore don't depend on buffer size or alignment, as long as no single buffer
 * holds a whole timeout's worth of interior silence. When the run reaches the timeout:
 * - before any audible frame -> [SilenceDecision.NoAudio] (the leading-silence abort), or
 * - after audio has started -> [SilenceDecision.Ended] (the track ends after the last audible
 *   buffer, not at [SilenceDecision.Ended.runStartFrame]: a caller dropping whole held silent
 *   buffers keeps the last audible buffer's own tail, up to one buffer of the silent run).
 *
 * Shorter gaps are mid-track silence: [SilenceDecision.Audible] reports how many held frames to
 * play back before the audible buffer.
 *
 * The cache writer applies the whole rule as it renders (so every played track has its held
 * trailing silent buffers cut already); the generator applies the leading half and re-checks it
 * on cached files, which is idempotent because the writer only keeps a leading run shorter than
 * the timeout.
 */
class SilenceTracker(
    sampleRate: Int,
    timeoutMs: Long = STALL_TIMEOUT_MS,
) {
    init {
        require(sampleRate >= 0) { "sampleRate must be >= 0 (was $sampleRate)." }
        require(timeoutMs > 0) { "timeoutMs must be > 0 (was $timeoutMs)." }
    }

    // A zero-rate source (some broken rips report 0 Hz) yields a zero-frame timeout: a silent
    // buffer still fails immediately, while a buffer with audible samples is accepted.
    private val timeoutFrames: Long = sampleRate.toLong() * timeoutMs / MILLIS_PER_SECOND_LONG

    /** Frames fed so far, across every buffer. */
    private var framesFed: Long = 0L

    /** Whole silent buffers fed since the last audible buffer. */
    private var heldFrames: Long = 0L

    /** Absolute frame where the current silent run began (just past the last audible frame). */
    private var runStart: Long = 0L

    /** True once any buffer with audible audio has been fed. */
    var audibleStarted: Boolean = false
        private set

    /** Whole silent buffers currently held awaiting audible audio or the timeout. */
    val pendingSilentFrames: Long get() = heldFrames

    /** Classify [frameCount] frames of [buffer]; non-positive counts change nothing. */
    fun onBuffer(buffer: ShortArray, frameCount: Int): SilenceDecision {
        if (frameCount <= 0) return SilenceDecision.KeepPending(heldFrames)
        val bufferStart = framesFed
        framesFed += frameCount
        val firstAudible = firstAudibleFrame(buffer, frameCount)
        return when {
            firstAudible < 0 -> {
                heldFrames += frameCount
                if (framesFed - runStart < timeoutFrames) SilenceDecision.KeepPending(heldFrames) else terminal()
            }

            // The run (tail, held buffers, this buffer's silent prefix) reached the timeout.
            timeoutFrames > 0 && bufferStart + firstAudible - runStart >= timeoutFrames -> terminal()

            else -> audible(bufferStart + lastAudibleFrame(buffer, frameCount) + 1)
        }
    }

    private fun audible(newRunStart: Long): SilenceDecision {
        val pending = heldFrames
        heldFrames = 0L
        runStart = newRunStart
        audibleStarted = true
        return SilenceDecision.Audible(pending)
    }

    private fun terminal(): SilenceDecision = if (audibleStarted) {
        SilenceDecision.Ended(heldFrames, runStart)
    } else {
        SilenceDecision.NoAudio(heldFrames)
    }
}
