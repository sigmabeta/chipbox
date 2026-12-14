package net.sigmabeta.chipbox.player.common

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SilenceRuleTest {

    @Test
    fun `leading silence holds four seconds then fails at five`() {
        val tracker = SilenceTracker(sampleRate = SAMPLE_RATE)
        val silent = ShortArray(1_000 * SHORTS_PER_FRAME)

        assertEquals(SilenceDecision.KeepPending(1_000), tracker.onBuffer(silent, 1_000))
        assertEquals(SilenceDecision.KeepPending(2_000), tracker.onBuffer(silent, 1_000))
        assertEquals(SilenceDecision.KeepPending(3_000), tracker.onBuffer(silent, 1_000))
        assertEquals(SilenceDecision.KeepPending(4_000), tracker.onBuffer(silent, 1_000))

        assertEquals(SilenceDecision.NoAudio(5_000), tracker.onBuffer(silent, 1_000))
        assertFalse(tracker.audibleStarted)
    }

    @Test
    fun `leading silence shorter than the timeout releases with its pending count`() {
        val tracker = SilenceTracker(sampleRate = SAMPLE_RATE)
        val silent = ShortArray(1_000 * SHORTS_PER_FRAME)
        val audible = audibleBuffer(1_000)

        assertEquals(SilenceDecision.KeepPending(1_000), tracker.onBuffer(silent, 1_000))
        assertEquals(SilenceDecision.KeepPending(2_000), tracker.onBuffer(silent, 1_000))
        assertEquals(SilenceDecision.Audible(2_000), tracker.onBuffer(audible, 1_000))
        assertTrue(tracker.audibleStarted)
        assertEquals(0L, tracker.pendingSilentFrames)
    }

    @Test
    fun `audible first buffer starts playback without pending silence`() {
        val tracker = SilenceTracker(sampleRate = SAMPLE_RATE)

        assertEquals(SilenceDecision.Audible(0), tracker.onBuffer(audibleBuffer(500), 500))
        assertTrue(tracker.audibleStarted)
    }

    @Test
    fun `silence prefix inside an otherwise audible buffer counts toward the timeout`() {
        val tracker = SilenceTracker(sampleRate = SAMPLE_RATE)
        val silent = ShortArray(1_000 * SHORTS_PER_FRAME)
        repeat(4) { tracker.onBuffer(silent, 1_000) }
        // 4 000 + 500 = 4 500 < 5 000.
        val mixed = audibleBufferFrom(1_000, audibleStart = 500)

        assertEquals(SilenceDecision.Audible(4_000), tracker.onBuffer(mixed, 1_000))
        assertTrue(tracker.audibleStarted)
    }

    @Test
    fun `leading silence ending at the timeout fails even with audio later in the buffer`() {
        val tracker = SilenceTracker(sampleRate = SAMPLE_RATE)
        val silent = ShortArray(1_000 * SHORTS_PER_FRAME)
        repeat(4) { tracker.onBuffer(silent, 1_000) }
        tracker.onBuffer(silent, 900)
        // 4 900 + 100 = 5 000 exactly.
        val mixed = audibleBufferFrom(1_000, audibleStart = 100)

        assertEquals(SilenceDecision.NoAudio(5_000), tracker.onBuffer(mixed, 1_000))
        assertFalse(tracker.audibleStarted)
    }

    @Test
    fun `short silent gap after audio is held then released with its frame count`() {
        val tracker = SilenceTracker(sampleRate = SAMPLE_RATE)
        val silent = ShortArray(1_000 * SHORTS_PER_FRAME)
        tracker.onBuffer(audibleBuffer(1_000), 1_000)

        assertEquals(SilenceDecision.KeepPending(1_000), tracker.onBuffer(silent, 1_000))
        assertEquals(SilenceDecision.KeepPending(2_000), tracker.onBuffer(silent, 1_000))
        assertEquals(SilenceDecision.Audible(2_000), tracker.onBuffer(audibleBuffer(1_000), 1_000))
        assertTrue(tracker.audibleStarted)
        assertEquals(0L, tracker.pendingSilentFrames)
    }

    @Test
    fun `five second silent run after audio ends the track`() {
        val tracker = SilenceTracker(sampleRate = SAMPLE_RATE)
        val silent = ShortArray(1_000 * SHORTS_PER_FRAME)
        tracker.onBuffer(audibleBuffer(1_000), 1_000)
        repeat(4) { tracker.onBuffer(silent, 1_000) }

        assertEquals(SilenceDecision.Ended(5_000), tracker.onBuffer(silent, 1_000))
    }

    @Test
    fun `silence prefix after audio reaching the timeout ends the track before the audio`() {
        val tracker = SilenceTracker(sampleRate = SAMPLE_RATE)
        val silent = ShortArray(1_000 * SHORTS_PER_FRAME)
        tracker.onBuffer(audibleBuffer(1_000), 1_000)
        repeat(4) { tracker.onBuffer(silent, 1_000) }
        tracker.onBuffer(silent, 900)
        val mixed = audibleBufferFrom(1_000, audibleStart = 100)

        assertEquals(SilenceDecision.Ended(5_000), tracker.onBuffer(mixed, 1_000))
    }

    @Test
    fun `resetPendingSilence drops the held run without forgetting audio started`() {
        val tracker = SilenceTracker(sampleRate = SAMPLE_RATE)
        val silent = ShortArray(1_000 * SHORTS_PER_FRAME)
        tracker.onBuffer(audibleBuffer(1_000), 1_000)
        tracker.onBuffer(silent, 1_000)

        tracker.resetPendingSilence()

        assertEquals(0L, tracker.pendingSilentFrames)
        assertTrue(tracker.audibleStarted)
        assertEquals(SilenceDecision.Audible(0), tracker.onBuffer(audibleBuffer(1_000), 1_000))
    }

    @Test
    fun `non-positive frame counts are ignored`() {
        val tracker = SilenceTracker(sampleRate = SAMPLE_RATE)

        assertEquals(SilenceDecision.KeepPending(0), tracker.onBuffer(ShortArray(0), 0))
        assertEquals(SilenceDecision.KeepPending(0), tracker.onBuffer(audibleBuffer(10), -1))
        assertFalse(tracker.audibleStarted)
    }

    @Test
    fun `the no-audio message reports the shared timeout in whole seconds`() {
        assertEquals(
            "Track produced no audio within the first 5 seconds.",
            NO_AUDIO_ERROR_MESSAGE,
        )
    }

    private fun audibleBuffer(frames: Int): ShortArray =
        ShortArray(frames * SHORTS_PER_FRAME) { AUDIBLE_SAMPLE }

    private fun audibleBufferFrom(frames: Int, audibleStart: Int): ShortArray {
        val buffer = ShortArray(frames * SHORTS_PER_FRAME)
        for (frame in audibleStart until frames) {
            buffer[frame * SHORTS_PER_FRAME] = AUDIBLE_SAMPLE
            buffer[frame * SHORTS_PER_FRAME + 1] = AUDIBLE_SAMPLE
        }
        return buffer
    }

    private companion object {
        const val SAMPLE_RATE = 1_000
        const val AUDIBLE_SAMPLE: Short = 1_000
    }
}
