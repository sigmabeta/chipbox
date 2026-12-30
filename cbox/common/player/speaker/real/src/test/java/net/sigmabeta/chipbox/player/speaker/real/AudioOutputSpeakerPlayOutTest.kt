package net.sigmabeta.chipbox.player.speaker.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTime
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent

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
}
