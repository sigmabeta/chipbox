package net.sigmabeta.chipbox.player.speaker.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.speaker.OutputSilenceInfo
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent

/**
 * Which silence [AudioOutputSpeaker] counts, publishes and logs: that in the music, and not that after the end, in
 * a pause, in a seek or while the output reopens. Over the same [Rig] as [AudioOutputSpeakerPlayOutTest].
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class AudioOutputSpeakerSilenceTest {

    @Test
    fun `the silence after the end of the queue is not a short render`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 5)
        rig.speaker.play()
        delay(SETTLE_MS)

        assertEquals(1, rig.dryCount)
        assertEquals(0L, rig.outputs.single().shortFrames)
        rig.speaker.release()
    }

    @Test
    fun `a pause while the speaker is dry leaves no short render`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 5)
        rig.speaker.play()
        delay(SETTLE_MS)
        rig.speaker.pause()
        delay(LONG_PAUSE_MS)
        rig.speaker.play()
        delay(SETTLE_MS)

        assertEquals(0L, rig.outputs.single().shortFrames)
        rig.speaker.release()
    }

    @Test
    fun `the silence while a seek moves the producer is not a short render`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 5)
        rig.speaker.play()
        delay(5)
        rig.speaker.seek {
            delay(SETTLE_MS)
            true
        }
        rig.queue(buffers = 5)
        delay(SETTLE_MS)

        assertEquals(0L, rig.outputs.single().shortFrames)
        rig.speaker.release()
    }

    @Test
    fun `silence after the end is neither counted nor warned about`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 5)
        rig.speaker.play()
        delay(SETTLE_MS)
        rig.queue(buffers = 5)
        delay(2 * SETTLE_MS)
        rig.speaker.stop()

        assertEquals(OutputSilenceInfo(shortfallFrames = 0L, underrunFrames = 0L), rig.silence)
        assertEquals(1, rig.silenceLines.size, "only the line at the stop: ${rig.silenceLines}")
        assertTrue("0 frames not there in time, 0 frames underrun" in rig.silenceLines.single())
        rig.speaker.release()
    }

    @Test
    fun `a gap that ends before the output has run dry is counted and logged`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 1)
        rig.speaker.play()
        // The ring is empty by then, and the output still plays what it rendered ahead, with silence behind it.
        delay(40)
        rig.queue(buffers = 1)
        delay(5)
        assertEquals(0, rig.dryCount)
        delay(SETTLE_MS)
        rig.queue(buffers = 1)
        delay(5)

        val gap = rig.outputs.single().heard.dropWhile { it == 0 }.drop(BUFFER_FRAMES).takeWhile { it == 0 }.size
        assertTrue(gap > 0)
        assertEquals(gap.toLong(), rig.silence?.shortfallFrames)
        assertEquals(1, rig.silenceLines.size)
        assertTrue(rig.silenceLines.single().startsWith("w: "))
        rig.speaker.release()
    }

    @Test
    fun `counts that keep growing are logged now and then and at the end`() = runTest {
        val rig = Rig(this)
        rig.speaker.play()
        repeat(300) {
            rig.queue(buffers = 2)
            rig.outputs.lastOrNull()?.let { it.underrunFrames = (it.underrunFrames ?: 0L) + 7L }
            delay(100)
        }
        assertTrue(rig.silenceLines.size in 2..4, "30 s give a line every 10 s: ${rig.silenceLines}")
        val total = rig.outputs.single().underrunFrames
        rig.speaker.stop()

        assertEquals(total, rig.silence?.underrunFrames)
        assertTrue("$total frames underrun" in rig.silenceLines.last())
        rig.speaker.release()
    }

    @Test
    fun `an output that cannot count underruns says so`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 2)
        rig.speaker.play()
        delay(5)
        rig.outputs.single().underrunFrames = null
        rig.speaker.stop()

        assertEquals(OutputSilenceInfo(shortfallFrames = 0L, underrunFrames = null), rig.silence)
        assertTrue("an unknown number of frames underrun" in rig.silenceLines.single())
        rig.speaker.release()
    }

    @Test
    fun `a disconnect logs the counts of the stream that closed and starts over`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 5)
        rig.speaker.play()
        delay(5)
        rig.outputs.single().underrunFrames = 9L
        rig.outputs.single().disconnect()

        assertTrue("9 frames underrun" in rig.silenceLines.single())
        rig.speaker.stop()
        assertEquals(2, rig.silenceLines.size)
        assertEquals(0L, rig.silence?.underrunFrames)
        rig.speaker.release()
    }

    @Test
    fun `a disconnect that can't be reopened keeps the counts of the stream`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 5)
        rig.speaker.play()
        delay(5)
        val output = rig.outputs.single()
        output.underrunFrames = 9L
        output.refusesToStart = true
        output.disconnect()
        rig.speaker.stop()

        assertTrue(rig.events.any { it is SpeakerEvent.Error })
        assertTrue("9 frames underrun" in rig.silenceLines.single())
        assertEquals(OutputSilenceInfo(shortfallFrames = 0L, underrunFrames = 9L), rig.silence)
        rig.speaker.release()
    }

    @Test
    fun `a gap that a pause falls in is counted`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 1)
        rig.speaker.play()
        delay(IN_GAP_MS)
        val gap = rig.outputs.single().silentFrames
        assertTrue(gap > 0)
        rig.speaker.pause()
        delay(LONG_PAUSE_MS)
        rig.queue(buffers = 1)
        rig.speaker.play()
        delay(5)
        assertEquals(0, rig.dryCount)
        rig.speaker.stop()

        assertEquals(gap.toLong(), rig.silence?.shortfallFrames)
        rig.speaker.release()
    }

    @Test
    fun `a pause after the end of the queue does not make its silence a gap`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 1)
        rig.speaker.play()
        delay(IN_GAP_MS)
        rig.speaker.pause()
        rig.speaker.play()
        delay(SETTLE_MS)
        assertEquals(1, rig.dryCount)
        rig.queue(buffers = 1)
        delay(5)
        rig.speaker.stop()

        assertEquals(0L, rig.silence?.shortfallFrames)
        rig.speaker.release()
    }

    @Test
    fun `a gap that a disconnect falls in is counted`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 1)
        rig.speaker.play()
        delay(IN_GAP_MS)
        val gap = rig.outputs.single().silentFrames
        rig.outputs.single().disconnect()
        rig.queue(buffers = 1)
        delay(5)
        assertEquals(0, rig.dryCount)
        rig.speaker.stop()

        assertEquals(gap.toLong(), rig.silence?.shortfallFrames)
        rig.speaker.release()
    }

    @Test
    fun `silence between a resume and the first buffer after it is not a gap`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 2)
        rig.speaker.play()
        delay(IN_GAP_MS)
        val output = rig.outputs.single()
        assertEquals(0, output.silentFrames, "the speaker's queue is only just empty")
        rig.speaker.pause()
        rig.speaker.play()
        // The speaker looks for a buffer every few milliseconds, and finds one the second time.
        delay(1)
        rig.queue(buffers = 1)
        rig.onNextTake = { output.play(BURST) }
        delay(5)
        assertEquals(0, rig.dryCount)
        assertEquals(BURST, output.silentFrames, "one burst was rendered before the buffer came")
        rig.speaker.stop()

        assertEquals(0L, rig.silence?.shortfallFrames)
        rig.speaker.release()
    }

    @Test
    fun `silence between a reopening and the first buffer after it is not a gap`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 2)
        rig.speaker.play()
        delay(IN_GAP_MS)
        val output = rig.outputs.single()
        output.disconnect()
        val fromReopening = output.silentFrames
        rig.queue(buffers = 1)
        rig.onNextTake = { output.play(BURST) }
        delay(5)
        assertEquals(0, rig.dryCount)
        assertTrue(output.silentFrames > fromReopening)
        rig.speaker.stop()

        assertEquals(0L, rig.silence?.shortfallFrames)
        rig.speaker.release()
    }

    @Test
    fun `silence of two pauses without a buffer in between is not a gap`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 2)
        rig.speaker.play()
        delay(IN_GAP_MS)
        rig.speaker.pause()
        rig.speaker.play()
        delay(10)
        assertTrue(rig.outputs.single().silentFrames > 0)
        rig.speaker.pause()
        rig.queue(buffers = 1)
        rig.speaker.play()
        delay(5)
        assertEquals(0, rig.dryCount)
        rig.speaker.stop()

        assertEquals(0L, rig.silence?.shortfallFrames)
        rig.speaker.release()
    }

    @Test
    fun `a gap after the first buffer after a resume is counted`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 2)
        rig.speaker.play()
        delay(IN_GAP_MS)
        rig.speaker.pause()
        rig.queue(buffers = 1)
        rig.speaker.play()
        delay(70)
        val gap = rig.outputs.single().silentFrames
        assertTrue(gap > 0)
        rig.queue(buffers = 1)
        delay(5)
        assertEquals(0, rig.dryCount)
        rig.speaker.stop()

        assertEquals(gap.toLong(), rig.silence?.shortfallFrames)
        rig.speaker.release()
    }

    @Test
    fun `a gap well after a reopening in the middle of the queue is counted`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 3)
        rig.speaker.play()
        // Between two buffers, so that the speaker isn't waiting for any.
        rig.onNextTake = { rig.onNextTake = { rig.outputs.single().disconnect() } }
        delay(5)
        val output = rig.outputs.single()
        val fromReopening = output.silentFrames
        while (output.silentFrames == fromReopening) delay(1)
        rig.queue(buffers = 1)
        // Long enough for the speaker to look for it, and not for the output to render more.
        delay(6)
        val gap = output.silentFrames - fromReopening
        assertEquals(0, rig.dryCount)
        rig.speaker.stop()

        assertEquals(gap.toLong(), rig.silence?.shortfallFrames)
        rig.speaker.release()
    }

    @Test
    fun `a gap that ends while the output reopens is counted`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 1)
        rig.speaker.play()
        delay(IN_GAP_MS)
        val output = rig.outputs.single()
        val gap = output.silentFrames
        output.onStarting = { rig.deliver() }
        output.disconnect()
        rig.speaker.stop()

        assertEquals(gap.toLong(), rig.silence?.shortfallFrames)
        rig.speaker.release()
    }

    @Test
    fun `silence from reopening is left out of a gap that ends meanwhile`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 1)
        rig.speaker.play()
        delay(IN_GAP_MS)
        val output = rig.outputs.single()
        val gap = output.silentFrames
        output.onStarted = { rig.deliver() }
        output.disconnect()
        assertTrue(output.silentFrames > gap)
        rig.speaker.stop()

        assertEquals(gap.toLong(), rig.silence?.shortfallFrames)
        rig.speaker.release()
    }

    @Test
    fun `a gap that ends while reopening fails is not counted for the next output`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 1)
        rig.speaker.play()
        delay(IN_GAP_MS)
        val output = rig.outputs.single()
        output.onStarting = {
            rig.deliver()
            error("no device")
        }
        output.disconnect()
        rig.queue(buffers = 2)
        delay(10)
        assertEquals(2, rig.outputs.size)
        assertEquals(0L, rig.silence?.shortfallFrames)
        rig.speaker.stop()

        assertEquals(0L, rig.silence?.shortfallFrames)
        rig.speaker.release()
    }

    @Test
    fun `silence after the speaker gave up on the output playing out is not a gap`() = runTest {
        // Slow enough not to be done after 3 s, and never still for long enough to be given up on before.
        val rig = Rig(this, tickMs = 1_000L)
        rig.queue(buffers = 1)
        rig.speaker.play()
        delay(3_100)
        assertEquals(1, rig.dryCount)
        delay(1_000)
        assertTrue(rig.outputs.single().silentFrames > 0)
        rig.queue(buffers = 1)
        delay(5)
        rig.speaker.stop()

        assertEquals(0L, rig.silence?.shortfallFrames)
        rig.speaker.release()
    }
}
