package net.sigmabeta.chipbox.player.speaker.real

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * [RealSpeaker]'s Android ring against SAGE's `AndroidAudioOutput` feeder: SAGE keeps an 8,192-frame
 * queue at its target, renders `burst` = `framesPerBurst` clamped to 2,048 frames back to back with
 * no wait while `queued + burst <= target`, and Oboe consumes `framesPerBurst` frames per callback.
 * The writer refills the speaker's ring only between refill intervals, so every render in an
 * interval must fit in the ring or SAGE pads the shortfall with silence.
 */
internal class RealSpeakerRingTest {

    @Test
    fun `the Android ring feeds 960-frame bursts without silence`() {
        assertNoShortRenders(framesPerBurst = 960)
    }

    @Test
    fun `the Android ring feeds 2,405-frame bursts without silence`() {
        assertNoShortRenders(framesPerBurst = 2_405)
    }

    @Test
    fun `the Android ring feeds 4,096-frame bursts without silence`() {
        assertNoShortRenders(framesPerBurst = 4_096)
    }

    @Test
    fun `the Android ring feeds two 1,922-frame callbacks before a refill without silence`() {
        assertNoShortRenders(framesPerBurst = 1_922, callbacksPerRefill = 2)
    }

    private fun assertNoShortRenders(framesPerBurst: Int, callbacksPerRefill: Int = 1) {
        val capacityFrames = RealSpeaker.RING_CAPACITY_FRAMES
        val ring = PcmRing(capacityFrames, channels = 2)
        val burst = framesPerBurst.coerceIn(1, SAGE_RING_CAPACITY_FRAMES / SAGE_MIN_BURSTS_IN_RING)
        val target = maxOf(burst * SAGE_HEADROOM_BURSTS, SAGE_HEADROOM_MILLIS * SAMPLE_RATE / MILLIS_PER_SECOND)
            .coerceAtMost(SAGE_RING_CAPACITY_FRAMES)
        val source = ShortArray(capacityFrames * 2) { 1 }
        val renderWindow = FloatArray(burst * 2)

        fun refillRing() {
            while (ring.bufferedFrames < capacityFrames) {
                val offered = ring.offer(
                    source,
                    offsetFrames = 0,
                    frames = capacityFrames - ring.bufferedFrames,
                )
                check(offered > 0) { "the writer must fill the ring between callbacks" }
            }
        }

        var sageQueuedFrames = target
        refillRing()
        repeat(CALLBACKS) { callback ->
            sageQueuedFrames -= framesPerBurst
            while (sageQueuedFrames + burst <= target) {
                val rendered = ring.read(renderWindow, burst)
                assertEquals(
                    burst,
                    rendered,
                    "burst $framesPerBurst callback $callback rendered $rendered frames, " +
                        "expected $burst (ring capacity $capacityFrames frames)",
                )
                sageQueuedFrames += burst
            }
            if ((callback + 1) % callbacksPerRefill == 0) refillRing()
        }
    }

    private companion object {
        /** SAGE's AndroidAudioOutput ring capacity. */
        const val SAGE_RING_CAPACITY_FRAMES = 8_192

        /** SAGE's AndroidAudioOutput burst clamp: the ring's fourth. */
        const val SAGE_MIN_BURSTS_IN_RING = 4

        const val SAGE_HEADROOM_BURSTS = 4
        const val SAGE_HEADROOM_MILLIS = 10
        const val SAMPLE_RATE = 48_000
        const val MILLIS_PER_SECOND = 1_000

        /** Enough callbacks to hit several callbacks that render twice. */
        const val CALLBACKS = 24
    }
}
