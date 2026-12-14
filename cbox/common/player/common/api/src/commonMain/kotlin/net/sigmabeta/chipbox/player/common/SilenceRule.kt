package net.sigmabeta.chipbox.player.common

/**
 * The one shared answer for a track whose leading silence reached [STALL_TIMEOUT_MS] without an
 * audible frame. Kept beside [SilenceTracker] so the cache writer, generator and perfbench all
 * report the exact same error text.
 */
val NO_AUDIO_ERROR_MESSAGE: String =
    "Track produced no audio within the first ${STALL_TIMEOUT_MS / MILLIS_PER_SECOND_LONG} seconds."

private const val MILLIS_PER_SECOND_LONG = 1_000L

/**
 * Verdict for one buffer fed to [SilenceTracker].
 *
 * [pendingSilentFrames] is the number of silent frames held before the audible audio in this
 * buffer (only whole silent buffers fed earlier, not any leading silence inside this buffer).
 */
sealed interface SilenceDecision {
    val pendingSilentFrames: Long

    /** The buffer contains audible audio; [pendingSilentFrames] silent frames were held before it. */
    data class Audible(override val pendingSilentFrames: Long) : SilenceDecision

    /** The whole buffer is silent and the run is still shorter than the shared timeout. */
    data class KeepPending(override val pendingSilentFrames: Long) : SilenceDecision

    /** The timeout passed before any audible frame: the track has no audio. */
    data class NoAudio(override val pendingSilentFrames: Long) : SilenceDecision

    /** The timeout passed after audio had started: end the track at the start of the silent run. */
    data class Ended(override val pendingSilentFrames: Long) : SilenceDecision
}

/**
 * The shared silence rule: [STALL_TIMEOUT_MS] of continuous digital silence means the track has
 * no more audio.
 *
 * Feed each buffer (up to [frameCount] frames) to [onBuffer]. Silent buffers are held as pending
 * until audible audio resumes (mid-track gaps shorter than the timeout stay as silence) or until
 * the run reaches the timeout:
 * - before any audible frame -> [SilenceDecision.NoAudio] (the leading-silence abort), or
 * - after audio has started -> [SilenceDecision.Ended] (trim at the start of the trailing run).
 *
 * Used by the generator, the cache writer and perfbench's uncached drain so all three apply the
 * same threshold with the same buffer granularity. The rule is idempotent across the cache writer
 * and generator layers: once the writer trims a trailing silent run, the generator never sees it.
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

    private var silentRunFrames: Long = 0L

    /** True once any buffer with audible audio has been fed. */
    var audibleStarted: Boolean = false
        private set

    /** Silent frames currently held awaiting audible audio or the timeout. */
    val pendingSilentFrames: Long get() = silentRunFrames

    /** Classify [frameCount] frames of [buffer]; non-positive counts change nothing. */
    fun onBuffer(buffer: ShortArray, frameCount: Int): SilenceDecision {
        if (frameCount <= 0) return SilenceDecision.KeepPending(silentRunFrames)
        val firstAudible = firstAudibleFrame(buffer, frameCount)
        return if (firstAudible < 0) {
            silentRunFrames += frameCount
            when {
                silentRunFrames < timeoutFrames -> SilenceDecision.KeepPending(silentRunFrames)
                audibleStarted -> SilenceDecision.Ended(silentRunFrames)
                else -> SilenceDecision.NoAudio(silentRunFrames)
            }
        } else {
            val runBeforeAudio = silentRunFrames + firstAudible
            if (timeoutFrames > 0 && runBeforeAudio >= timeoutFrames) {
                silentRunFrames = runBeforeAudio
                if (audibleStarted) {
                    SilenceDecision.Ended(runBeforeAudio)
                } else {
                    SilenceDecision.NoAudio(runBeforeAudio)
                }
            } else {
                val pending = silentRunFrames
                silentRunFrames = 0L
                audibleStarted = true
                SilenceDecision.Audible(pending)
            }
        }
    }

    /** Discard the pending silent run, e.g. because the reader moved past it with a seek. */
    fun resetPendingSilence() {
        silentRunFrames = 0L
    }
}
