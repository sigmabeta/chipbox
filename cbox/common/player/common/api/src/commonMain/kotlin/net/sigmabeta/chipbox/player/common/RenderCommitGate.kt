package net.sigmabeta.chipbox.player.common

/**
 * Verdict of [RenderCommitGate] for one rendered buffer: what the cache writer does with it.
 */
sealed interface RenderCommit {
    /** The buffer is silent and the run is under the timeout: hold it back, write nothing yet. */
    data object Hold : RenderCommit

    /**
     * Write [zeroFramesBefore] zero frames (a held mid-track gap shorter than the timeout, so it
     * plays back in its place), then the buffer's first [frames] frames. The gate has already
     * measured the buffer's loudness; the zero frames are not measured.
     */
    data class Commit(val zeroFramesBefore: Long, val frames: Int) : RenderCommit

    /**
     * Trailing silence reached the timeout after audio had started: the track ends after the last
     * committed buffer and the [droppedFrames] held silent frames are never written. The silent
     * run began at absolute frame [silentFromFrame] (counted over everything fed).
     */
    data class Ended(val droppedFrames: Long, val silentFromFrame: Long) : RenderCommit

    /** The timeout passed before any audible frame: the track has no audio. */
    data object NoAudio : RenderCommit
}

/**
 * The render-ahead cache writer's per-buffer rule, as one pure unit: the shared silence rule
 * ([SilenceTracker]) decides which buffers are written, and every written buffer — only those, so
 * trailing silence is trimmed before it is measured — feeds one BS.1770 measurement ([EbuR128]).
 *
 * Feed each rendered buffer, in order, to [onBuffer] and act on its [RenderCommit]. [loudnessLufs]
 * and [truePeakDbtp] are the measurement so far: progressive while rendering, final once the
 * track has ended. The app's cache writer runs it in process; the web app's emulator worker runs
 * the same class next to the emulator, so there is one implementation of the rule.
 *
 * Not thread-safe; one instance per render.
 */
class RenderCommitGate(sampleRate: Int) {
    private val silence = SilenceTracker(sampleRate)

    private val measurer = EbuR128(sampleRate)

    /** Integrated loudness of every committed buffer so far, or NaN before the first 400 ms. */
    var loudnessLufs: Double = Double.NaN
        private set

    /** True peak of every committed buffer so far, or -Infinity before any audible peak. */
    var truePeakDbtp: Double = Double.NEGATIVE_INFINITY
        private set

    /** Classify (and, when it is written, measure) the first [frameCount] frames of [buffer]. */
    fun onBuffer(buffer: ShortArray, frameCount: Int): RenderCommit =
        when (val decision = silence.onBuffer(buffer, frameCount)) {
            is SilenceDecision.KeepPending -> RenderCommit.Hold

            is SilenceDecision.NoAudio -> RenderCommit.NoAudio

            is SilenceDecision.Ended -> RenderCommit.Ended(decision.pendingSilentFrames, decision.runStartFrame)

            is SilenceDecision.Audible -> {
                measurer.process(buffer, frameCount)
                loudnessLufs = measurer.integratedLoudness()
                truePeakDbtp = measurer.truePeakDbtp()
                RenderCommit.Commit(decision.pendingSilentFrames, frameCount)
            }
        }
}
