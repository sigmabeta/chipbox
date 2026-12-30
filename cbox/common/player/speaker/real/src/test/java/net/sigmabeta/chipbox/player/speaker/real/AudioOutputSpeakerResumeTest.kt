package net.sigmabeta.chipbox.player.speaker.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent

/**
 * What is heard when [AudioOutputSpeaker] resumes after a pause for which its queue was just empty and the output
 * played on for a moment, so that the output asks for audio as soon as it is resumed. Over the same [Rig] as
 * [AudioOutputSpeakerPlayOutTest].
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class AudioOutputSpeakerResumeTest {

    @Test
    fun `buffers that wait for a resume follow what was heard before the pause without silence`() = runTest {
        val rig = Rig(this)
        val sent = rig.playAndPause() + rig.queue(buffers = 3)
        rig.speaker.play()
        delay(SETTLE_MS)

        rig.assertHeardWithoutSilence(sent)
        assertEquals(0L, rig.silence?.shortfallFrames)
        rig.speaker.release()
    }

    @Test
    fun `buffers smaller than what the output asks for leave no silence either`() = runTest {
        val rig = Rig(this)
        val sent = rig.playAndPause(playedIntoPause = 400) + rig.queue(buffers = 10, frames = 70)
        rig.speaker.play()
        delay(SETTLE_MS)

        rig.assertHeardWithoutSilence(sent)
        assertEquals(0L, rig.silence?.shortfallFrames)
        rig.speaker.release()
    }

    @Test
    fun `a full queue is no reason to wait for the output that is yet to be resumed`() = runTest {
        // Only the output makes room, and the write would drop the rest after a while.
        val rig = Rig(this, ringFrames = 600, writeStallMs = STALL_MS)
        val first = rig.queue(buffers = 1)
        rig.speaker.play()
        delay(5)
        rig.outputs.single().framesPlayedIntoPause = 400
        rig.speaker.pause()
        val sent = first + rig.queue(buffers = 4, frames = 200)
        rig.speaker.play()
        delay(SETTLE_MS)

        rig.assertHeardWithoutSilence(sent)
        assertTrue(rig.hatchet.formatted.none { "Dropping" in it }, "${rig.hatchet.formatted}")
        rig.speaker.release()
    }

    @Test
    fun `an output that asks for more than the queue holds gets the rest late but in order`() = runTest {
        val rig = Rig(this, ringFrames = 300, writeStallMs = STALL_MS)
        rig.queue(buffers = 1, frames = 300)
        rig.speaker.play()
        delay(5)
        val output = rig.outputs.single()
        output.framesPlayedIntoPause = 400
        rig.speaker.pause()
        val heard = output.heard.size
        // As much again as fits, since nothing makes room in the real time that a write waits.
        val sent = rig.queue(buffers = 6, frames = 100)
        rig.speaker.play()
        delay(SETTLE_MS)

        val expected = sent.take(300) + List(100) { 0 } + sent.drop(300)
        assertEquals(expected, output.heard.drop(heard).take(expected.size))
        rig.speaker.release()
    }

    @Test
    fun `a resume with nothing queued plays what is left at once`() = runTest {
        val rig = Rig(this)
        val sent = rig.playAndPause()
        rig.speaker.play()
        delay(1)
        assertFalse(rig.outputs.single().isPaused)
        delay(SETTLE_MS)

        rig.assertHeardWithoutSilence(sent)
        assertEquals(1, rig.dryCount)
        rig.speaker.release()
    }

    @Test
    fun `a pause before the first buffer after a resume keeps the output paused`() = runTest {
        val rig = Rig(this)
        val sent = rig.playAndPause() + rig.queue(buffers = 3)
        val heard = rig.outputs.single().heard.size
        rig.speaker.play()
        // The consume loop has started, and is about to look for a buffer.
        yield()
        assertEquals(3, rig.queuedCount)
        rig.speaker.pause()
        assertTrue(rig.outputs.single().isPaused)
        delay(LONG_PAUSE_MS)
        assertEquals(heard, rig.outputs.single().heard.size)

        rig.speaker.play()
        delay(SETTLE_MS)
        rig.assertHeardWithoutSilence(sent)
        rig.speaker.release()
    }

    @Test
    fun `a seek before the first buffer after a resume plays the target in one piece`() = runTest {
        val rig = Rig(this)
        val old = rig.playAndPause()
        rig.queue(buffers = 3)
        rig.speaker.play()
        yield()
        rig.assertSeekPlaysInOnePiece(isPaused = false)
        assertEquals(old, rig.outputs.single().music.take(old.size), "the old audio ends while the producer moves")
        rig.speaker.release()
    }

    @Test
    fun `a seek in a pause plays the target in one piece`() = runTest {
        val rig = Rig(this)
        rig.playAndPause()
        rig.assertSeekPlaysInOnePiece(isPaused = true)
        rig.speaker.release()
    }

    @Test
    fun `a stop before the first buffer after a resume leaves nothing for the next play`() = runTest {
        val rig = Rig(this)
        rig.playAndPause()
        rig.queue(buffers = 3)
        rig.speaker.play()
        yield()
        rig.speaker.stop()
        assertFalse(rig.outputs.single().isStarted)

        // A stop leaves the queue to the producer.
        val _ = rig.speaker.seek()
        val sent = rig.queue(buffers = 3)
        delay(SETTLE_MS)
        assertEquals(2, rig.outputs.size)
        assertEquals(sent, rig.outputs.last().heard.take(sent.size))
        rig.speaker.release()
    }

    @Test
    fun `a disconnect before the first buffer after a resume goes on with that buffer`() = runTest {
        val rig = Rig(this)
        rig.playAndPause()
        val sent = rig.queue(buffers = 3)
        rig.speaker.play()
        yield()
        rig.outputs.single().disconnect()
        delay(SETTLE_MS)

        assertEquals(sent, rig.outputs.single().music.takeLast(sent.size))
        assertTrue(rig.events.none { it is SpeakerEvent.Error })
        rig.speaker.release()
    }

    @Test
    fun `a track at another rate that waits for a resume starts once the one before was heard`() = runTest {
        val rig = Rig(this)
        val first = rig.playAndPause()
        val second = rig.queue(buffers = 3, trackId = 2L, rate = 32_000)
        rig.speaker.play()
        delay(SETTLE_MS)

        assertEquals(first, rig.outputs[0].music)
        assertEquals(second, rig.outputs[1].heard.take(second.size))
        rig.speaker.release()
    }

    @Test
    fun `the end of the last track doesn't wait until all that is queued after it was discarded`() = runTest {
        val rig = Rig(this)
        val sent = rig.playAndPause()
        rig.speaker.playOutTrack(1L)
        rig.queue(buffers = 3, trackId = 2L)
        var wasPaused = true
        rig.onNextTake = { rig.onNextTake = { wasPaused = rig.outputs.single().isPaused } }
        rig.speaker.play()
        delay(SETTLE_MS)

        assertFalse(wasPaused, "a producer may go on for long")
        assertEquals(sent, rig.outputs.single().music)
        rig.speaker.release()
    }

    /** Plays until the speaker's queue is just empty and the output is still full, then pauses, for which the
     *  output plays [playedIntoPause] more. Returns what was sent. */
    private suspend fun Rig.playAndPause(playedIntoPause: Int = 200): List<Int> {
        val sent = queue(buffers = 2)
        speaker.play()
        delay(IN_GAP_MS)
        val output = outputs.single()
        assertEquals(0, output.silentFrames)
        output.framesPlayedIntoPause = playedIntoPause
        speaker.pause()
        return sent
    }

    /** Seeks to where the producer is slow to send more than a small buffer. The output is empty then, and asks for
     *  more than that at once. [isPaused] is whether playback is, and so the output while the producer moves. */
    private suspend fun Rig.assertSeekPlaysInOnePiece(isPaused: Boolean) {
        val output = outputs.single()
        var heard = 0
        var sent = emptyList<Int>()
        speaker.seek {
            delay(SETTLE_MS)
            if (isPaused) assertTrue(output.isPaused, "a seek in a pause must not end it")
            heard = output.heard.size
            sent = queue(buffers = 1, frames = 100)
            true
        }
        delay(5)
        sent = sent + queue(buffers = 3)
        delay(SETTLE_MS)

        // In a pause the device keeps what it held, which no flush reaches.
        val tail = if (isPaused) DEVICE_FRAMES else 0
        val afterSeek = output.heard.drop(heard + tail).dropWhile { it == 0 }
        assertEquals(sent.first(), afterSeek.first(), "heard first after the seek")
        assertEquals(sent, afterSeek.take(sent.size))
        assertEquals(0L, silence?.shortfallFrames)
    }

    private fun Rig.assertHeardWithoutSilence(sent: List<Int>) =
        assertEquals(sent, outputs.single().heard.take(sent.size))
}
