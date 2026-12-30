package net.sigmabeta.chipbox.player.speaker.real

import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.chipbox.player.buffer.ConsumerBufferManager
import net.sigmabeta.chipbox.player.resampler.Resampler
import net.sigmabeta.chipbox.player.speaker.OutputSilenceInfo
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent
import net.sigmabeta.sage.audio.output.AudioOutput
import net.sigmabeta.sage.audio.output.AudioOutputError
import net.sigmabeta.sage.audio.output.AudioOutputErrorListener
import net.sigmabeta.sage.audio.output.AudioPerformanceMode
import net.sigmabeta.sage.audio.output.AudioRenderer
import net.sigmabeta.sage.audio.output.AudioSharingMode
import net.sigmabeta.sage.audio.output.AudioStreamFacts
import net.sigmabeta.sage.audio.output.AudioStreamOptions
import net.sigmabeta.sage.testing.RecordingHatchet

/**
 * What the output still holds when the queue ends or the sample rate changes is heard before the output is
 * stopped. Runs the real consume loop in virtual time over a [PipeOutput], which renders ahead of what
 * it plays as the platform outputs do.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class AudioOutputSpeakerPlayOutTest {

    @Test
    fun `the end of the queue is heard before the speaker reports it has run dry`() = runTest {
        val rig = Rig(this, stopWhenDry = true)
        val sent = rig.queue(buffers = 5)
        rig.speaker.play()
        delay(SETTLE_MS)

        assertEquals(sent, rig.outputs.single().music)
        assertEquals(1, rig.dryCount)
        assertFalse(rig.outputs.single().isStarted)
        rig.speaker.release()
    }

    @Test
    fun `the end of the queue is heard when resampling`() = runTest {
        val rig = Rig(this, stopWhenDry = true, resampler = CopyingResampler())
        val sent = rig.queue(buffers = 5)
        rig.speaker.play()
        delay(SETTLE_MS)

        assertEquals(sent, rig.outputs.single().music)
        assertEquals(1, rig.dryCount)
        rig.speaker.release()
    }

    @Test
    fun `a track at another rate starts once the one before was heard`() = runTest {
        val rig = Rig(this)
        val first = rig.queue(buffers = 3, trackId = 1L, rate = 44_100)
        val second = rig.queue(buffers = 3, trackId = 2L, rate = 32_000)
        rig.speaker.play()
        delay(SETTLE_MS)

        assertEquals(listOf(44_100, 32_000), rig.outputs.map { it.sampleRate })
        assertEquals(first, rig.outputs[0].music)
        assertEquals(second, rig.outputs[1].music)
        assertEquals(1, rig.dryCount, "only the end of the queue is dry")
        rig.speaker.release()
    }

    @Test
    fun `a resampled track at another rate goes on in the same output without a gap`() = runTest {
        val rig = Rig(this, resampler = CopyingResampler())
        val sent = rig.queue(buffers = 3, trackId = 1L, rate = 44_100) +
            rig.queue(buffers = 3, trackId = 2L, rate = 32_000)
        rig.speaker.play()
        delay(SETTLE_MS)

        val output = rig.outputs.single()
        assertEquals(sent, output.music)
        assertEquals(sent, output.heard.take(sent.size), "no silence between the tracks")
        assertEquals(32_000, rig.speaker.debugInfo().value.resampler?.inputRateHz)
        rig.speaker.release()
    }

    @Test
    fun `stop during the wait cuts at once`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 5)
        rig.speaker.play()
        delay(MID_TAIL_MS)

        val before = testScheduler.currentTime
        rig.speaker.stop()

        assertEquals(before, testScheduler.currentTime)
        assertFalse(rig.outputs.single().isStarted)
        assertEquals(0, rig.dryCount)
        rig.speaker.release()
    }

    @Test
    fun `a seek or a skip during the wait cuts at once and leaves nothing to wait for`() = runTest {
        for (cut in listOf<suspend (AudioOutputSpeaker) -> Unit>({ it.seek() }, { it.switchTo(9L) })) {
            val rig = Rig(this)
            rig.queue(buffers = 5)
            rig.speaker.play()
            delay(MID_TAIL_MS)

            val before = testScheduler.currentTime
            cut(rig.speaker)
            assertEquals(before, testScheduler.currentTime)
            val heard = rig.outputs.single().music.size
            delay(1)
            assertEquals(1, rig.dryCount, "the queue is empty and what was in the output is gone")

            delay(SETTLE_MS)
            assertTrue(rig.outputs.single().music.size - heard <= DEVICE_FRAMES)
            rig.speaker.release()
        }
    }

    @Test
    fun `a pause during the wait holds and resume plays the rest`() = runTest {
        val rig = Rig(this, stopWhenDry = true)
        val sent = rig.queue(buffers = 5)
        rig.speaker.play()
        delay(MID_TAIL_MS)

        rig.speaker.pause()
        val heard = rig.outputs.single().music.size
        delay(LONG_PAUSE_MS)
        assertEquals(heard, rig.outputs.single().music.size)
        assertEquals(0, rig.dryCount)

        rig.speaker.play()
        delay(SETTLE_MS)
        assertEquals(sent, rig.outputs.single().music)
        assertEquals(1, rig.dryCount)
        rig.speaker.release()
    }

    @Test
    fun `a pause while waiting to change rate loses nothing of either track`() = runTest {
        val rig = Rig(this)
        val first = rig.queue(buffers = 3, trackId = 1L, rate = 44_100)
        val second = rig.queue(buffers = 3, trackId = 2L, rate = 32_000)
        rig.speaker.play()
        delay(MID_TAIL_MS)

        rig.speaker.pause()
        assertEquals(1, rig.outputs.size, "still on the first track")
        delay(LONG_PAUSE_MS)
        rig.speaker.play()
        delay(SETTLE_MS)

        assertEquals(first, rig.outputs[0].music)
        assertEquals(second, rig.outputs[1].music)
        rig.speaker.release()
    }

    @Test
    fun `a skip while waiting to change rate drops the buffer that waited`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 3, trackId = 1L, rate = 44_100)
        rig.queue(buffers = 1, trackId = 2L, rate = 32_000)
        rig.speaker.play()
        delay(MID_TAIL_MS)

        rig.speaker.seek()
        val third = rig.queue(buffers = 2, trackId = 3L, rate = 32_000)
        delay(SETTLE_MS)

        assertEquals(third, rig.outputs[1].music)
        rig.speaker.release()
    }

    @Test
    fun `an output that stops advancing is given up on`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 5)
        rig.speaker.play()
        delay(MID_TAIL_MS)
        rig.outputs.single().isStuck = true

        delay(GIVE_UP_MS)
        assertEquals(1, rig.dryCount)
        rig.speaker.release()
    }

    @Test
    fun `an output that stops advancing does not hold up a track at another rate`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 3, trackId = 1L, rate = 44_100)
        val second = rig.queue(buffers = 3, trackId = 2L, rate = 32_000)
        rig.speaker.play()
        delay(MID_TAIL_MS)
        rig.outputs.single().isStuck = true

        delay(GIVE_UP_MS + SETTLE_MS)
        assertEquals(second, rig.outputs[1].music)
        rig.speaker.release()
    }

    @Test
    fun `an output that a write gave up on is not waited for again before a track at another rate`() = runTest {
        val rig = Rig(this, ringFrames = 1_000, writeStallMs = STALL_MS)
        rig.queue(buffers = 1, trackId = 1L, rate = 44_100)
        rig.speaker.play()
        delay(5)
        rig.outputs.single().isStuck = true
        // Two fit in the ring; the rest are written to an output that takes nothing.
        rig.queue(buffers = 6, trackId = 1L, rate = 44_100)
        val second = rig.queue(buffers = 2, trackId = 2L, rate = 32_000)

        // The writes wait in real time, the rest in virtual time.
        val writing = measureTime { delay(20) }
        assertEquals(2, rig.outputs.size, "the next track must not wait for the stuck output")
        assertTrue(writing < (3 * STALL_MS).milliseconds, "only one write waits in full, took $writing")
        delay(SETTLE_MS)
        assertEquals(second, rig.outputs[1].music)
        rig.speaker.release()
    }

    @Test
    fun `an output that plays again after a write gave up on it is waited for again`() = runTest {
        val rig = Rig(this, ringFrames = 1_000, writeStallMs = STALL_MS)
        rig.queue(buffers = 1)
        rig.speaker.play()
        delay(5)
        rig.outputs.single().isStuck = true
        rig.queue(buffers = 4)
        delay(20)
        assertEquals(1, rig.dryCount, "nothing to wait for")

        rig.outputs.single().isStuck = false
        delay(SETTLE_MS)
        val sent = rig.queue(buffers = 2)
        delay(50)
        assertEquals(1, rig.dryCount)
        delay(SETTLE_MS)
        assertEquals(sent, rig.outputs.single().music.takeLast(sent.size))
        assertEquals(2, rig.dryCount)
        rig.speaker.release()
    }

    @Test
    fun `an output that stays stuck ends in an error instead of swallowing the queue`() = runTest {
        val rig = Rig(this, resampler = CopyingResampler(), ringFrames = 1_000, writeStallMs = SHORT_STALL_MS)
        rig.stopOnError = true
        rig.queue(buffers = 1)
        rig.speaker.play()
        delay(5)
        val stuck = rig.outputs.single()
        stuck.isStuck = true
        rig.queue(buffers = 20, trackId = 1L, rate = 44_100)
        rig.queue(buffers = 40, trackId = 2L, rate = 32_000)
        delay(SETTLE_MS)

        assertEquals(1, rig.events.count { it is SpeakerEvent.Error })
        assertTrue(rig.queuedCount > 0, "the rest of the queue must not be swallowed")
        assertFalse(stuck.isStarted)

        // As play after an error does: the queue is made anew.
        rig.speaker.seek()
        val sent = rig.queue(buffers = 2, trackId = 3L)
        delay(SETTLE_MS)
        assertEquals(sent, rig.outputs.last().music)
        assertEquals(1, rig.events.count { it is SpeakerEvent.Error })
        rig.speaker.release()
    }

    @Test
    fun `an output that recovers in time carries on without an error`() = runTest {
        val rig = Rig(this, ringFrames = 1_000, writeStallMs = SHORT_STALL_MS)
        rig.queue(buffers = 1)
        rig.speaker.play()
        delay(5)
        rig.outputs.single().isStuck = true
        // The second doesn't fit. Nothing is written after it, since that would take real time too.
        rig.queue(buffers = 2)
        delay(20)
        assertEquals(1, rig.dryCount, "given up on")

        rig.outputs.single().isStuck = false
        delay(SETTLE_MS)
        Thread.sleep(2 * SHORT_STALL_MS)
        val sent = rig.queue(buffers = 2)
        delay(SETTLE_MS)
        assertTrue(rig.events.none { it is SpeakerEvent.Error })
        assertEquals(sent, rig.outputs.single().music.takeLast(sent.size))
        rig.speaker.release()
    }

    @Test
    fun `the time an output is paused does not count as stuck`() = runTest {
        val rig = Rig(this, ringFrames = 1_000, writeStallMs = SHORT_STALL_MS)
        rig.queue(buffers = 1)
        rig.speaker.play()
        delay(5)
        rig.outputs.single().isStuck = true
        // The second doesn't fit. Nothing is written after it, since that would take real time too.
        rig.queue(buffers = 2)
        delay(20)
        assertEquals(1, rig.dryCount, "given up on")

        rig.speaker.pause()
        rig.outputs.single().isStuck = false
        Thread.sleep(3 * SHORT_STALL_MS)
        delay(LONG_PAUSE_MS)
        // Written before the resumed output has asked for anything.
        rig.queue(buffers = 1)
        rig.speaker.play()
        delay(SETTLE_MS)
        assertTrue(rig.events.none { it is SpeakerEvent.Error })
        rig.speaker.release()
    }

    @Test
    fun `an output that stands still is given up on well before the director blames the track`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 3, trackId = 1L, rate = 44_100)
        val second = rig.queue(buffers = 3, trackId = 2L, rate = 32_000)
        rig.speaker.play()
        delay(MID_TAIL_MS)
        rig.outputs.single().isStuck = true

        delay(1_300)
        assertEquals(2, rig.outputs.size)
        delay(SETTLE_MS)
        assertEquals(second, rig.outputs[1].music)
        rig.speaker.release()
    }

    @Test
    fun `an output that takes the largest bursts two at a time at 8 kHz is not cut short`() = runTest {
        val rig = Rig(this, stopWhenDry = true, tickMs = 1_024, framesPerTick = 8_192)
        val sent = rig.queue(buffers = 20, rate = 8_000)
        rig.speaker.play()
        delay(5_000)

        assertEquals(sent, rig.outputs.single().music)
        assertEquals(1, rig.dryCount)
        rig.speaker.release()
    }

    @Test
    fun `seeks in quick succession after opening do not keep lengthening the wait`() = runTest {
        val rig = Rig(this)
        rig.speaker.play()
        repeat(20) {
            rig.queue(buffers = 1)
            delay(20)
            rig.speaker.seek()
        }
        val dryBefore = rig.dryCount
        val sent = rig.queue(buffers = 3)
        while (rig.dryCount == dryBefore) delay(1)

        val heard = rig.outputs.single().heard
        assertEquals(sent, heard.filter { it != 0 }.takeLast(sent.size))
        val silence = heard.takeLastWhile { it == 0 }.size
        assertTrue(silence <= 5 * RING_FRAMES, "waited $silence frames too long")
        rig.speaker.release()
    }

    @Test
    fun `a buffer that comes late but in time is no underrun`() = runTest {
        val rig = Rig(this)
        val first = rig.queue(buffers = 3)
        rig.speaker.play()
        delay(MID_TAIL_MS)
        assertEquals(0, rig.dryCount)
        val sent = first + rig.queue(buffers = 3)
        delay(MID_TAIL_MS)

        assertEquals(0, rig.dryCount)
        delay(SETTLE_MS)
        assertEquals(sent, rig.outputs.single().heard.take(sent.size), "no silence between the buffers")
        rig.speaker.release()
    }

    @Test
    fun `a genuine underrun is reported once and playback goes on`() = runTest {
        val rig = Rig(this)
        val first = rig.queue(buffers = 3)
        rig.speaker.play()
        delay(SETTLE_MS)
        assertEquals(1, rig.dryCount)
        assertEquals(first, rig.outputs.single().music)

        val second = rig.queue(buffers = 3)
        delay(SETTLE_MS)
        assertEquals(2, rig.dryCount)
        assertEquals(first + second, rig.outputs.single().music)
        rig.speaker.release()
    }

    @Test
    fun `seeks neither shorten nor lengthen the wait`() = runTest {
        for (countsFlushed in listOf(false, true)) {
            for (seekAfterMs in listOf(5L, 80L)) {
                val rig = Rig(this, countsFlushed = countsFlushed)
                rig.speaker.play()
                repeat(8) {
                    rig.queue(buffers = 5)
                    delay(seekAfterMs)
                    rig.speaker.seek()
                }
                val dryBefore = rig.dryCount
                val sent = rig.queue(buffers = 3)
                val output = rig.outputs.single()
                while (rig.dryCount == dryBefore) delay(1)

                val case = "countsFlushed=$countsFlushed, seekAfterMs=$seekAfterMs"
                assertEquals(sent, output.music.takeLast(sent.size), case)
                // Seeks before the output has even filled once leave the wait on the long side.
                if (seekAfterMs > 5L) {
                    assertTrue(output.heard.takeLastWhile { it == 0 }.size <= 2 * BURST, case)
                }
                rig.speaker.release()
            }
        }
    }

    @Test
    fun `silence the output counted in an underrun of its own does not shorten the wait`() = runTest {
        val rig = Rig(this, stopWhenDry = true)
        val sent = rig.queue(buffers = 5)
        rig.speaker.play()
        delay(MID_TAIL_MS)
        rig.outputs.single().framesPlayed += 1_000L
        delay(SETTLE_MS)

        assertEquals(sent, rig.outputs.single().music)
        rig.speaker.release()
    }

    @Test
    fun `an output reopened after a disconnect still plays its end`() = runTest {
        val rig = Rig(this, stopWhenDry = true)
        val sent = rig.queue(buffers = 5)
        rig.speaker.play()
        delay(MID_TAIL_MS)
        val output = rig.outputs.single()
        output.disconnect()
        delay(SETTLE_MS)

        assertEquals(sent.last(), output.music.last())
        assertEquals(1, rig.dryCount)
        rig.speaker.release()
    }

    @Test
    fun `an output that failed is not waited for`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 5)
        rig.speaker.play()
        delay(MID_TAIL_MS)
        rig.outputs.single().fail()
        delay(10)

        assertTrue(rig.events.any { it is SpeakerEvent.Error })
        assertEquals(1, rig.dryCount)
        rig.speaker.release()
    }

    @Test
    fun `the position runs up to the end and neither past it nor back`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 3)
        val endMs = 3L * BUFFER_FRAMES * 1_000 / 44_100
        rig.speaker.play()
        val positions = List(SETTLE_MS.toInt() / 5) {
            delay(5)
            rig.speaker.currentPositionMs()
        }

        assertEquals(positions.sorted(), positions)
        assertEquals(endMs, positions.last())
        rig.speaker.release()
    }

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

    // ---- fixtures ----

    private class Rig(
        scope: TestScope,
        stopWhenDry: Boolean = false,
        resampler: Resampler? = null,
        countsFlushed: Boolean = false,
        // Room for everything a test queues, so that no write waits in real time.
        ringFrames: Int = 16_384,
        writeStallMs: Long = 2_000L,
        tickMs: Long = TICK_MS,
        framesPerTick: Int = FRAMES_PER_TICK,
    ) {
        val outputs = mutableListOf<PipeOutput>()
        val events = mutableListOf<SpeakerEvent>()
        val hatchet = RecordingHatchet()
        val silence get() = speaker.debugInfo().value.outputSilence
        val silenceLines get() = hatchet.formatted.filter { "in the music" in it }
        val dryCount get() = events.count { it is SpeakerEvent.Buffering }

        /** Stop the speaker on an error, as the director does. */
        var stopOnError = false
        val queuedCount get() = buffers.count

        private val buffers = QueuedBuffers()
        private var nextSample = 1
        private var nextFrame = 0L
        private var lastTrackId = 0L

        val speaker = AudioOutputSpeaker(
            bufferManager = buffers,
            hatchet = hatchet,
            resampler = resampler,
            outputSampleRateHz = 48_000,
            outputOptions = AudioStreamOptions(channelCount = AudioStreamOptions.STEREO),
            outputFactory = { rate, _, renderer -> PipeOutput(rate, renderer, countsFlushed).also { outputs += it } },
            dispatcher = StandardTestDispatcher(scope.testScheduler),
            ringCapacityFrames = ringFrames,
            writeStallTimeoutNanos = writeStallMs * 1_000_000,
            timeSource = scope.testScheduler.timeSource,
        )

        init {
            // Samples are compared as they were queued.
            speaker.setFadeInEnabled(false)
            scope.backgroundScope.launch {
                while (true) {
                    delay(tickMs)
                    outputs.forEach { it.play(framesPerTick) }
                }
            }
            val unconfined = UnconfinedTestDispatcher(scope.testScheduler)
            scope.backgroundScope.launch(unconfined) {
                speaker.events().collect { event ->
                    events += event
                    // As the director does when the last track has been played out.
                    val isDone = stopWhenDry && event is SpeakerEvent.Buffering
                    if (isDone || (stopOnError && event is SpeakerEvent.Error)) scope.launch { speaker.stop() }
                }
            }
        }

        /** Queues [buffers] buffers and returns their left samples, each unlike any other and never silent. */
        fun queue(buffers: Int, trackId: Long = 1L, rate: Int = 44_100): List<Int> {
            if (trackId != lastTrackId) nextFrame = 0L
            lastTrackId = trackId
            return List(buffers) {
                val samples = List(BUFFER_FRAMES) { nextSample++ % Short.MAX_VALUE + 1 }
                this.buffers.queue(
                    AudioBuffer(
                        trackId = trackId,
                        sampleRate = rate,
                        frameIndex = nextFrame,
                        data = ShortArray(BUFFER_FRAMES * 2) { samples[it / 2].toShort() },
                        fadeStartMs = 60_000L,
                        fadeLengthMs = 0L,
                    ),
                )
                nextFrame += BUFFER_FRAMES
                samples
            }.flatten()
        }
    }

    /**
     * Keeps [RING_FRAMES] frames rendered ahead of a device that holds [DEVICE_FRAMES] more, as SAGE's Android
     * output does: a flush drops the first and not the second, and the frames dropped don't count as
     * played unless [countsFlushed], as on a desktop line.
     */
    private class PipeOutput(
        override val sampleRate: Int,
        private val renderer: AudioRenderer,
        private val countsFlushed: Boolean,
    ) : AudioOutput {
        /** The left sample of every frame played, silence included. */
        val heard = mutableListOf<Int>()
        val music get() = heard.filter { it != 0 }

        var isStarted = false
            private set
        var isStuck = false

        override var framesPlayed = 0L

        var underrunFrames: Long? = 0L

        /** Frames of silence rendered, whether the speaker wrote them or left them out. */
        var silentFrames = 0
            private set

        /** Whether the platform refuses to open a stream, from now on. */
        var refusesToStart = false

        /** The frames that renders returned too few, but for the first fill, as SAGE counts them. */
        var shortFrames = 0L
            private set

        override val streamFacts get() = AudioStreamFacts(
            performanceMode = AudioPerformanceMode.None,
            sharingMode = AudioSharingMode.Shared,
            framesPerBurst = BURST,
            latencyMillis = null,
            channelCount = 2,
            shortfallFrames = if (isStarted) shortFrames else 0L,
            underrunFrames = if (isStarted) underrunFrames else null,
        )

        private var isPaused = false
        private var listener: AudioOutputErrorListener? = null
        private val ring = ArrayDeque<Int>()
        private val device = ArrayDeque<Int>()

        fun play(frames: Int) {
            if (!isStarted || isPaused || isStuck) return
            fillDevice()
            repeat(frames) {
                heard += device.removeFirst()
                fillDevice()
            }
            framesPlayed += frames
        }

        fun disconnect() = checkNotNull(listener)
            .onError(AudioOutputError(AudioOutputError.Kind.Disconnected, "unplugged"))

        fun fail() = checkNotNull(listener).onError(AudioOutputError(AudioOutputError.Kind.StreamFailed, "boom"))

        private fun fillDevice() {
            while (device.size < DEVICE_FRAMES) {
                device += ring.removeFirst()
                renderAhead()
            }
        }

        private fun renderAhead() {
            while (ring.size + BURST <= RING_FRAMES) {
                val window = FloatArray(BURST * 2)
                val rendered = renderer.render(window, BURST)
                shortFrames += BURST - rendered
                repeat(BURST) { frame ->
                    ring += if (frame < rendered) (window[frame * 2] * PcmRing.PCM_FULL_SCALE).roundToInt() else 0
                    if (ring.last() == 0) silentFrames++
                }
            }
        }

        override fun start() {
            if (isStarted) return
            check(!refusesToStart) { "no device" }
            isStarted = true
            renderAhead()
            shortFrames = 0L
            underrunFrames = 0L
        }

        override fun stop() {
            isStarted = false
            isPaused = false
            ring.clear()
            device.clear()
        }

        override fun pause() {
            isPaused = isStarted
        }

        override fun resume() {
            isPaused = false
        }

        override fun flush() {
            if (countsFlushed) framesPlayed += ring.size
            ring.clear()
            renderAhead()
        }

        override fun setErrorListener(listener: AudioOutputErrorListener?) {
            this.listener = listener
        }
    }

    /** Hands every frame through, whatever the rates, and says it converted. */
    private class CopyingResampler : Resampler {
        override fun process(
            input: ShortArray,
            inputFrames: Int,
            inputRate: Int,
            outputRate: Int,
            output: ShortArray,
        ): Int {
            input.copyInto(output, endIndex = inputFrames * 2)
            return inputFrames
        }

        override fun maxOutputFrames(inputFrames: Int, inputRate: Int, outputRate: Int): Int = inputFrames

        override fun reset() = Unit
    }

    private class QueuedBuffers : ConsumerBufferManager {
        private val full = Channel<AudioBuffer>(Channel.UNLIMITED)

        var count = 0
            private set

        fun queue(buffer: AudioBuffer) {
            check(full.trySend(buffer).isSuccess)
            count++
        }

        override fun checkForNextAudioBuffer(): AudioBuffer? = full.tryReceive().getOrNull()?.also { count-- }

        override suspend fun waitForNextAudioBuffer(): AudioBuffer = full.receive().also { count-- }

        override suspend fun recycleShortArray(data: ShortArray) = Unit

        override suspend fun drain() {
            while (full.tryReceive().isSuccess) count--
        }
    }

    private companion object {
        const val BUFFER_FRAMES = 500
        const val BURST = 100
        const val RING_FRAMES = 400
        const val DEVICE_FRAMES = 200

        const val TICK_MS = 10L
        const val FRAMES_PER_TICK = 100

        /** The queue is empty and the output still plays, in every test that uses it. */
        const val MID_TAIL_MS = 60L

        /** One buffer has left the speaker's queue, and the output still plays it. Between two ticks. */
        const val IN_GAP_MS = 42L

        /** Longer than all that a test queues takes to play. */
        const val SETTLE_MS = 1_000L

        /** Longer than the speaker waits for an output. */
        const val LONG_PAUSE_MS = 10_000L
        const val GIVE_UP_MS = 3_100L

        /** How long a write waits, in real time, for an output that takes nothing. */
        const val STALL_MS = 300L
        const val SHORT_STALL_MS = 50L
    }
}
