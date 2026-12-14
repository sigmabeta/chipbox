package net.sigmabeta.chipbox.player.common

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The tracker must measure true continuous silence, so the same PCM fed in different buffer sizes
 * (the cache writer reads 4096 frames, the generator 2048, both shifted by trims and seeks) reaches
 * the same verdicts at the same positions.
 */
class SilenceRuleAlignmentTest {

    @Test
    fun `a gap of exactly the timeout ends the track whatever the buffer size`() {
        // 1 kHz, so the 5 s timeout is 5 000 frames. The first gap is one frame short of it and
        // plays as silence; the second is exactly the timeout and ends the track at its start.
        val pcm = pcmOf(
            audible(1_500),
            silent(4_999),
            audible(1_300),
            silent(5_000),
            audible(700),
        )

        val expected = Verdict.Ended(runStartFrame = 1_500L + 4_999L + 1_300L)
        BUFFER_SIZES.forEach { size ->
            assertEquals(expected, verdictOf(pcm, size), "buffer size $size")
        }
    }

    @Test
    fun `a gap one frame short of the timeout plays through whatever the buffer size`() {
        val pcm = pcmOf(
            audible(1_500),
            silent(4_999),
            audible(1_300),
            silent(4_999),
            audible(700),
        )

        BUFFER_SIZES.forEach { size ->
            assertEquals(Verdict.PlayedThrough, verdictOf(pcm, size), "buffer size $size")
        }
    }

    @Test
    fun `leading silence of exactly the timeout fails whatever the buffer size`() {
        val failing = pcmOf(silent(5_000), audible(3_000))
        val playing = pcmOf(silent(4_999), audible(3_000))

        BUFFER_SIZES.forEach { size ->
            assertEquals(Verdict.NoAudio, verdictOf(failing, size), "buffer size $size")
            assertEquals(Verdict.PlayedThrough, verdictOf(playing, size), "buffer size $size")
        }
    }

    private sealed interface Verdict {
        data object PlayedThrough : Verdict
        data object NoAudio : Verdict
        data class Ended(val runStartFrame: Long) : Verdict
    }

    private fun verdictOf(pcm: ShortArray, bufferFrames: Int): Verdict {
        val tracker = SilenceTracker(sampleRate = SAMPLE_RATE)
        val totalFrames = pcm.size / SHORTS_PER_FRAME
        val buffer = ShortArray(bufferFrames * SHORTS_PER_FRAME)
        var offset = 0
        var verdict: Verdict = Verdict.PlayedThrough
        while (offset < totalFrames && verdict == Verdict.PlayedThrough) {
            val frames = minOf(bufferFrames, totalFrames - offset)
            pcm.copyInto(buffer, 0, offset * SHORTS_PER_FRAME, (offset + frames) * SHORTS_PER_FRAME)
            when (val decision = tracker.onBuffer(buffer, frames)) {
                is SilenceDecision.NoAudio -> verdict = Verdict.NoAudio
                is SilenceDecision.Ended -> verdict = Verdict.Ended(decision.runStartFrame)
                is SilenceDecision.Audible, is SilenceDecision.KeepPending -> Unit
            }
            offset += frames
        }
        return verdict
    }

    private fun audible(frames: Int) = ShortArray(frames * SHORTS_PER_FRAME) { AUDIBLE_SAMPLE }

    private fun silent(frames: Int) = ShortArray(frames * SHORTS_PER_FRAME)

    private fun pcmOf(vararg parts: ShortArray): ShortArray =
        parts.fold(ShortArray(0)) { acc, part -> acc + part }

    private companion object {
        const val SAMPLE_RATE = 1_000
        const val AUDIBLE_SAMPLE: Short = 1_000

        /** The writer's and generator's buffer sizes, plus an odd size that aligns with nothing. */
        val BUFFER_SIZES = listOf(4_096, 2_048, 1_531)
    }
}
