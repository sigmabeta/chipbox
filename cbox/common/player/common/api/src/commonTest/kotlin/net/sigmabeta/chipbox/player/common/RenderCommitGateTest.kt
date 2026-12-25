package net.sigmabeta.chipbox.player.common

import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RenderCommitGateTest {

    @Test
    fun `an audible buffer is committed with no zero frames before it`() {
        val gate = RenderCommitGate(SAMPLE_RATE)

        assertEquals(RenderCommit.Commit(zeroFramesBefore = 0, frames = 1_000), gate.onBuffer(tone(1_000), 1_000))
    }

    @Test
    fun `a short silent gap is held, then committed as zero frames before the next audible buffer`() {
        val gate = RenderCommitGate(SAMPLE_RATE)

        gate.onBuffer(tone(1_000), 1_000)
        assertEquals(RenderCommit.Hold, gate.onBuffer(silence(1_000), 1_000))
        assertEquals(RenderCommit.Hold, gate.onBuffer(silence(1_000), 1_000))
        assertEquals(RenderCommit.Commit(zeroFramesBefore = 2_000, frames = 1_000), gate.onBuffer(tone(1_000), 1_000))
    }

    @Test
    fun `trailing silence reaching the timeout ends the track and drops the held frames`() {
        val gate = RenderCommitGate(SAMPLE_RATE)
        gate.onBuffer(tone(1_000), 1_000)
        repeat(4) { assertEquals(RenderCommit.Hold, gate.onBuffer(silence(1_000), 1_000)) }

        val ended = gate.onBuffer(silence(1_000), 1_000)

        assertEquals(RenderCommit.Ended(droppedFrames = 5_000, silentFromFrame = 1_000), ended)
    }

    @Test
    fun `leading silence reaching the timeout is no audio`() {
        val gate = RenderCommitGate(SAMPLE_RATE)
        repeat(4) { assertEquals(RenderCommit.Hold, gate.onBuffer(silence(1_000), 1_000)) }

        assertEquals(RenderCommit.NoAudio, gate.onBuffer(silence(1_000), 1_000))
        assertTrue(gate.loudnessLufs.isNaN(), "nothing was committed, so nothing was measured")
        assertEquals(Double.NEGATIVE_INFINITY, gate.truePeakDbtp)
    }

    @Test
    fun `loudness measures exactly the committed buffers, not held silence or zero fill`() {
        val gate = RenderCommitGate(LOUDNESS_RATE)
        val reference = EbuR128(LOUDNESS_RATE)
        val loud = tone(LOUDNESS_RATE, amplitude = 12_000.0, rate = LOUDNESS_RATE)
        val quiet = tone(LOUDNESS_RATE, amplitude = 2_000.0, rate = LOUDNESS_RATE)

        // One second loud, a held 2 s gap (zero-filled on commit), one second quiet, then a
        // trailing run long enough to be trimmed. Only the two audible seconds are measured.
        gate.onBuffer(loud, LOUDNESS_RATE)
        reference.process(loud, LOUDNESS_RATE)
        gate.onBuffer(silence(LOUDNESS_RATE), LOUDNESS_RATE)
        gate.onBuffer(silence(LOUDNESS_RATE), LOUDNESS_RATE)
        gate.onBuffer(quiet, LOUDNESS_RATE)
        reference.process(quiet, LOUDNESS_RATE)
        repeat(5) { gate.onBuffer(silence(LOUDNESS_RATE), LOUDNESS_RATE) }

        assertEquals(reference.integratedLoudness(), gate.loudnessLufs)
        assertEquals(reference.truePeakDbtp(), gate.truePeakDbtp)
    }

    @Test
    fun `loudness is reported progressively as buffers are committed`() {
        val gate = RenderCommitGate(LOUDNESS_RATE)
        val reference = EbuR128(LOUDNESS_RATE)
        val buffer = tone(LOUDNESS_RATE / 4, rate = LOUDNESS_RATE)

        repeat(8) {
            gate.onBuffer(buffer, LOUDNESS_RATE / 4)
            reference.process(buffer, LOUDNESS_RATE / 4)
            assertEquals(reference.integratedLoudness(), gate.loudnessLufs, "after buffer $it")
            assertEquals(reference.truePeakDbtp(), gate.truePeakDbtp, "after buffer $it")
        }
    }

    private fun silence(frames: Int) = ShortArray(frames * SHORTS_PER_FRAME)

    private fun tone(frames: Int, amplitude: Double = 8_000.0, rate: Int = SAMPLE_RATE): ShortArray {
        val buffer = ShortArray(frames * SHORTS_PER_FRAME)
        for (frame in 0 until frames) {
            val sample = (amplitude * sin(2 * PI * TONE_HZ * frame / rate)).toInt().toShort()
            buffer[frame * SHORTS_PER_FRAME] = sample
            buffer[frame * SHORTS_PER_FRAME + 1] = sample
        }
        return buffer
    }

    private companion object {
        const val SAMPLE_RATE = 1_000

        /** BS.1770's K-weighting needs a real audio rate. */
        const val LOUDNESS_RATE = 48_000
        const val TONE_HZ = 97.0
    }
}
