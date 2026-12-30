package net.sigmabeta.chipbox.player.speaker.real

import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import net.sigmabeta.sage.audio.output.AudioOutput

/**
 * How much audio to queue before an output is told to play, so that all it asks for at once is there.
 *
 * SAGE's Android output renders four bursts (at least 10 ms) before it starts its stream. The device then takes
 * two more, which are rendered while the speaker is still held up in [AudioOutput.start]. What isn't queued by then
 * is heard as silence, after the audio that was. An output that kept audio through a pause needs less: at most what
 * the device took on its way into the pause, and what it takes on its way out.
 *
 * The burst is only known once a stream is open, and may be another one for the next stream: some phones go from 40
 * to 50 ms, and another device may have any. Nothing that Android says beforehand can be relied on. So the largest
 * one seen on a phone is assumed for an empty output, unless the last stream had small ones. Too much is better than
 * too little: what the output doesn't take at once stays in the ring until it has played, and that only delays what
 * acts before the ring.
 *
 * Threading: [opened] and [forgetBurst] may run on the output's render thread, the rest on the consume coroutine.
 */
internal class OutputFill(
    /** What the speaker's ring holds in steady play. */
    private val ringFrames: Int,
    /** The most to queue before a start; 0 to start with whatever there is. */
    private val maxStartFrames: Int,
    private val timeSource: TimeSource,
) {
    /** The most that is ever queued at once. */
    val capacityFrames = maxOf(ringFrames, maxStartFrames)

    /** Whether an empty output can ask for more at once than the ring holds in steady play. */
    val needsMoreThanRing = maxStartFrames > ringFrames

    private class Burst(val frames: Int, val sampleRate: Int)

    @Volatile
    private var streamBurst: Burst? = null

    private var waitingSince: TimeMark? = null

    /** The stream of [output] is open, which tells its burst. */
    fun opened(output: AudioOutput) {
        streamBurst = Burst(output.streamFacts.framesPerBurst, output.sampleRate)
    }

    /** The next stream may be on another device, with larger bursts. */
    fun forgetBurst() {
        streamBurst = null
    }

    /** For an output that was never started. */
    fun framesToStart(sampleRate: Int): Int = minOf(framesWhenEmpty(sampleRate), maxStartFrames)

    /** For one that was flushed in a pause, or whose stream has closed. */
    fun framesToRefill(sampleRate: Int): Int = minOf(framesWhenEmpty(sampleRate), capacityFrames)

    /** For one that kept its audio through a pause. */
    fun framesToResume(sampleRate: Int): Int =
        ((streamBurst ?: LARGEST_BURST).framesAt(sampleRate) * BURSTS_TO_RESUME).coerceIn(ringFrames, capacityFrames)

    /** Whether more audio was waited for long enough, counting from the first time this was asked. */
    fun hasWaited(): Boolean {
        val since = waitingSince ?: timeSource.markNow().also { waitingSince = it }
        return since.elapsedNow() >= MAX_WAIT
    }

    /** The output plays, or what was queued for it is gone: the next wait is another one. */
    fun endWait() {
        waitingSince = null
    }

    private fun framesWhenEmpty(sampleRate: Int): Int {
        val small = streamBurst?.takeIf { it.frames <= it.sampleRate / SMALL_BURSTS_PER_SECOND }
        val burst = (small ?: LARGEST_BURST).framesAt(sampleRate)
        return maxOf(burst * BURSTS_AHEAD, sampleRate / MIN_AHEAD_PER_SECOND) + burst * BURSTS_IN_DEVICE
    }

    /** How long a burst lasts depends little on the rate, but a resampling platform adds a few frames. */
    private fun Burst.framesAt(rate: Int): Int =
        if (rate == sampleRate) frames else (frames.toLong() * rate / sampleRate).toInt() + RESAMPLED_EXTRA_FRAMES

    private companion object {
        /** What SAGE's Android output keeps ahead of the device, or 10 ms if that is more. */
        const val BURSTS_AHEAD = 4
        const val MIN_AHEAD_PER_SECOND = 100

        const val BURSTS_IN_DEVICE = 2
        const val BURSTS_TO_RESUME = 2 * BURSTS_IN_DEVICE

        /** 50 ms. */
        val LARGEST_BURST = Burst(frames = 2_405, sampleRate = 48_000)

        /** Bursts of 25 ms or less are small. */
        const val SMALL_BURSTS_PER_SECOND = 40

        /** Up to 6 were seen. */
        const val RESAMPLED_EXTRA_FRAMES = 16

        /** A source that renders at three times the speed it plays at fills up the largest bursts within this. */
        val MAX_WAIT = 100.milliseconds
    }
}
