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
 * The burst is only known once a stream is open, and is a fixed time on a device whatever the rate. Until then
 * the largest one seen on a phone is assumed.
 *
 * Threading: [opened] may run on the output's render thread, the rest on the consume coroutine.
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

    private class Burst(val frames: Int, val sampleRate: Int)

    @Volatile
    private var burst = Burst(UNKNOWN_BURST_FRAMES, UNKNOWN_BURST_RATE)

    private var waitingSince: TimeMark? = null

    /** The stream of [output] is open, which tells its burst. */
    fun opened(output: AudioOutput) {
        burst = Burst(output.streamFacts.framesPerBurst, output.sampleRate)
    }

    /** For an output that was never started. */
    fun framesToStart(sampleRate: Int): Int = minOf(framesWhenEmpty(sampleRate), maxStartFrames)

    /** For one that was flushed in a pause, or whose stream has closed. */
    fun framesToRefill(sampleRate: Int): Int = minOf(framesWhenEmpty(sampleRate), capacityFrames)

    /** For one that kept its audio through a pause. */
    fun framesToResume(sampleRate: Int): Int =
        (burstAt(sampleRate) * BURSTS_TO_RESUME).coerceIn(ringFrames, capacityFrames)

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
        val burst = burstAt(sampleRate)
        return maxOf(burst * BURSTS_AHEAD, sampleRate / MIN_AHEAD_PER_SECOND) + burst * BURSTS_IN_DEVICE
    }

    /** Rounded up. */
    private fun burstAt(sampleRate: Int): Int = burst.let {
        ((it.frames.toLong() * sampleRate + it.sampleRate - 1) / it.sampleRate).toInt()
    }

    private companion object {
        /** What SAGE's Android output keeps ahead of the device, or 10 ms if that is more. */
        const val BURSTS_AHEAD = 4
        const val MIN_AHEAD_PER_SECOND = 100

        const val BURSTS_IN_DEVICE = 2
        const val BURSTS_TO_RESUME = 2 * BURSTS_IN_DEVICE

        /** 50 ms. */
        const val UNKNOWN_BURST_FRAMES = 2_405
        const val UNKNOWN_BURST_RATE = 48_000

        /** A source that renders at three times the speed it plays at fills up the largest bursts within this. */
        val MAX_WAIT = 100.milliseconds
    }
}
