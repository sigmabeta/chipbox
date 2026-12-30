package net.sigmabeta.chipbox.player.speaker.real

import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent

/**
 * What is heard when [AudioOutputSpeaker] starts, resumes or reopens an output that takes bursts of 1,922 frames, as
 * some phones do: four at once, and two more for the device before the start returns. Over the [Rig] of
 * [AudioOutputSpeakerPlayOutTest], with the ring that Android has.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class AudioOutputSpeakerStartTest {

    @Test
    fun `a first start plays the buffers that wait in one piece`() = runTest {
        val rig = largeBurstRig()
        var sent = rig.queueLarge(buffers = 7)
        rig.speaker.play()
        delay(1)
        sent = sent + rig.feed()
        delay(SETTLE_MS)

        rig.assertHeardInOnePiece(sent)
        rig.speaker.release()
    }

    @Test
    fun `a first start waits a moment for buffers that are still being rendered`() = runTest {
        val rig = largeBurstRig()
        var sent = rig.queueLarge(buffers = 1)
        rig.speaker.play()
        repeat(6) {
            delay(RENDER_MS)
            sent = sent + rig.queueLarge(buffers = 1)
        }
        sent = sent + rig.feed()
        delay(SETTLE_MS)

        rig.assertHeardInOnePiece(sent)
        assertEquals(1, rig.dryCount, "the end of the queue is the only time it runs dry")
        rig.speaker.release()
    }

    @Test
    fun `a resume plays the buffers that wait in one piece`() = runTest {
        val rig = largeBurstRig()
        var sent = rig.queueLarge(buffers = 7)
        rig.speaker.play()
        delay(1)
        sent = sent + rig.feed()
        // So that the output then asks for more than the ring holds in steady play.
        rig.outputs.single().framesPlayedIntoPause = LARGE_BURST * 3
        rig.speaker.pause()
        sent = sent + rig.queueLarge(buffers = 2)
        rig.speaker.play()
        delay(1)
        sent = sent + rig.queueLarge(buffers = 1) + rig.feed(buffers = 3)
        delay(SETTLE_MS)

        rig.assertHeardInOnePiece(sent)
        rig.speaker.release()
    }

    @Test
    fun `a seek in a pause plays the buffers that wait in one piece`() = runTest {
        val rig = largeBurstRig()
        rig.playAndPause()
        val output = rig.outputs.single()
        var sent = emptyList<Int>()
        val heard = output.heard.size
        rig.speaker.seek {
            sent = rig.queueLarge(buffers = 5)
            true
        }
        delay(MAX_WAIT_MS + 1)
        sent = sent + rig.feed()
        delay(SETTLE_MS)

        // What the device held is out of reach of the flush. No silence is heard after it either.
        assertSameFrames(sent, output.heard.drop(heard + LARGE_BURST * 2).take(sent.size))
        rig.speaker.release()
    }

    @Test
    fun `a reopening after a disconnect in a pause plays the buffers that wait in one piece`() = runTest {
        val rig = largeBurstRig()
        val sent = rig.playAndPause()
        val output = rig.outputs.single()
        val heard = output.heard.size
        output.disconnect()
        var all = sent + rig.queueLarge(buffers = 7)
        rig.speaker.play()
        delay(1)
        all = all + rig.feed(buffers = 3)
        delay(SETTLE_MS)

        rig.assertRestInOnePiece(all, heard)
        rig.speaker.release()
    }

    @Test
    fun `a disconnect while playing goes on with the buffers that wait in one piece`() = runTest {
        val rig = largeBurstRig()
        val sent = rig.playForAMoment()
        val output = rig.outputs.single()
        val heard = output.heard.size
        output.disconnect()
        var all = sent + rig.queueLarge(buffers = 7)
        delay(1)
        all = all + rig.feed(buffers = 3)
        delay(SETTLE_MS)

        rig.assertRestInOnePiece(all, heard)
        assertTrue(rig.events.none { it is SpeakerEvent.Error }, "${rig.events}")
        assertEquals(1, rig.dryCount, "the end of the queue is the only time it runs dry")
        assertEquals(1, rig.outputs.size)
        rig.speaker.release()
    }

    @Test
    fun `a disconnect at the end of the music plays what is left after a short wait`() = runTest {
        val rig = largeBurstRig()
        val sent = rig.playForAMoment()
        val output = rig.outputs.single()
        val heard = output.heard.size
        output.disconnect()
        delay(MAX_WAIT_MS - 10)
        assertEquals(heard, output.heard.size, "more may come")
        delay(SETTLE_MS)

        rig.assertRestInOnePiece(sent, heard)
        assertEquals(1, rig.dryCount)
        rig.speaker.release()
    }

    @Test
    fun `a pause while a reopening waits for buffers stays silent`() = runTest {
        val rig = largeBurstRig()
        var sent = rig.playForAMoment()
        val output = rig.outputs.single()
        val heard = output.heard.size
        output.disconnect()
        sent = sent + rig.queueLarge(buffers = 1)
        delay(RENDER_MS)
        rig.speaker.pause()
        delay(LONG_PAUSE_MS)
        assertEquals(heard, output.heard.size, "frames heard while paused")

        sent = sent + rig.queueLarge(buffers = 4)
        rig.speaker.play()
        delay(SETTLE_MS)
        rig.assertRestInOnePiece(sent, heard)
        rig.speaker.release()
    }

    @Test
    fun `a seek or a skip while a reopening waits for buffers plays only the target`() = runTest {
        for (isSkip in listOf(false, true)) {
            val rig = largeBurstRig()
            rig.playForAMoment()
            val output = rig.outputs.single()
            val heard = output.heard.size
            output.disconnect()
            delay(RENDER_MS)
            val trackId = if (isSkip) 2L else 1L
            if (isSkip) rig.speaker.switchTo(trackId) else rig.speaker.seek()
            val sent = rig.queue(buffers = 7, trackId = trackId, rate = RATE, frames = BUFFER)
            delay(SETTLE_MS)

            assertSameFrames(sent, output.heard.drop(heard).take(sent.size))
            rig.speaker.release()
        }
    }

    @Test
    fun `another disconnect while the output reopens during playback goes on playing`() = runTest {
        val rig = largeBurstRig()
        rig.playForAMoment()
        val output = rig.outputs.single()
        output.onStarted = {
            output.onStarted = {}
            // From the render thread of the new stream, which must not have to wait for the speaker.
            val listener = thread { output.disconnect() }
            listener.join(LISTENER_TIMEOUT_MS)
            assertFalse(listener.isAlive, "the listener waits for the speaker")
        }
        output.disconnect()
        rig.queueLarge(buffers = 7)
        delay(1)
        val sent = rig.queueLarge(buffers = 5)
        delay(SETTLE_MS)

        assertSameFrames(sent, output.music.takeLast(sent.size))
        assertTrue(rig.events.none { it is SpeakerEvent.Error }, "${rig.events}")
        rig.speaker.release()
    }

    @Test
    fun `another disconnect while the last audio reopens the output loses only what that stream took`() = runTest {
        val rig = largeBurstRig(burst = SMALL_BURST, stopWhenDry = true)
        val (sent, heard) = rig.playLastBuffersAndDisconnect()
        val output = rig.outputs.single()
        val lost = output.renderedFrames + 6 * SMALL_BURST
        output.onStarted = {
            output.onStarted = {}
            output.disconnect()
        }
        delay(SETTLE_MS)

        rig.assertRestInOnePiece(sent, heard)
        assertEquals(sent[lost], output.heard[heard], "the stream that opened took six bursts")
        assertEquals(1, rig.dryCount, "${rig.events}")
        rig.speaker.release()
    }

    @Test
    fun `an output that disconnects whenever it reopens is not waited for without end`() = runTest {
        val rig = largeBurstRig(burst = SMALL_BURST, stopWhenDry = true)
        rig.playLastBuffersAndDisconnect()
        val output = rig.outputs.single()
        var starts = 0
        output.onStarted = {
            starts++
            output.disconnect()
        }
        delay(LONG_PAUSE_MS)

        assertEquals(8, starts, "until the queue is empty, at six bursts a time")
        assertEquals(1, rig.dryCount, "${rig.events}")
        assertFalse(output.isStarted, "stopped, as at the end of the queue")
        rig.speaker.release()
    }

    @Test
    fun `an output that can't be reopened during playback is reported once`() = runTest {
        val rig = largeBurstRig()
        rig.stopOnError = true
        rig.playForAMoment()
        rig.events.clear()
        rig.outputs.single().refusesToStart = true
        rig.outputs.single().disconnect()
        rig.queueLarge(buffers = 5)
        delay(SETTLE_MS)

        assertEquals(1, rig.events.count { it is SpeakerEvent.Error }, "${rig.events}")
        assertTrue(rig.events.none { it is SpeakerEvent.Playing }, "${rig.events}")
        rig.speaker.release()
    }

    @Test
    fun `a track shorter than what the output asks for is played after a short wait`() = runTest {
        val rig = largeBurstRig()
        val sent = rig.queueLarge(buffers = 1)
        rig.speaker.play()
        delay(MAX_WAIT_MS - 10)
        assertFalse(rig.outputs.single().isStarted, "more may come")
        assertTrue(rig.events.none { it is SpeakerEvent.Playing }, "nothing is heard yet")
        delay(20)
        assertTrue(rig.outputs.single().isStarted)
        assertEquals(1, rig.events.count { it is SpeakerEvent.Playing })
        delay(SETTLE_MS)

        assertSameFrames(sent, rig.outputs.single().music)
        assertEquals(1, rig.dryCount)
        rig.speaker.release()
    }

    @Test
    fun `buffers that come too slowly are played when the wait is over`() = runTest {
        val rig = largeBurstRig()
        var sent = rig.queueLarge(buffers = 1)
        rig.speaker.play()
        repeat(4) {
            delay(BURST_MS)
            sent = sent + rig.queueLarge(buffers = 1)
        }
        assertTrue(rig.outputs.single().isStarted)
        delay(SETTLE_MS)

        assertSameFrames(sent, rig.outputs.single().music)
        rig.speaker.release()
    }

    @Test
    fun `a short track is not held back by one at another rate`() = runTest {
        val rig = largeBurstRig()
        val first = rig.queueLarge(buffers = 1)
        rig.queue(buffers = 1, trackId = 2L, rate = 32_000, frames = BUFFER)
        rig.speaker.play()
        delay(1)
        assertTrue(rig.outputs.single().isStarted)
        delay(SETTLE_MS)

        assertSameFrames(first, rig.outputs[0].music)
        rig.speaker.release()
    }

    @Test
    fun `a short last track is not held back by what is discarded after it`() = runTest {
        val rig = largeBurstRig()
        val sent = rig.queueLarge(buffers = 1)
        rig.speaker.playOutTrack(1L)
        rig.queue(buffers = 1, trackId = 2L, rate = RATE, frames = BUFFER)
        rig.speaker.play()
        delay(1)
        assertTrue(rig.outputs.single().isStarted)
        delay(SETTLE_MS)

        assertSameFrames(sent, rig.outputs.single().music)
        assertEquals(1, rig.events.count { it is SpeakerEvent.Playing })
        rig.speaker.release()
    }

    @Test
    fun `a pause before the start keeps the output closed and what was collected`() = runTest {
        val rig = largeBurstRig()
        var sent = rig.queueLarge(buffers = 1)
        rig.speaker.play()
        delay(RENDER_MS)
        rig.speaker.pause()
        delay(LONG_PAUSE_MS)
        assertFalse(rig.outputs.single().isStarted)

        sent = sent + rig.queueLarge(buffers = 6)
        rig.speaker.play()
        delay(SETTLE_MS)
        rig.assertHeardInOnePiece(sent)
        rig.speaker.release()
    }

    @Test
    fun `a seek or a skip before the start plays only the target`() = runTest {
        for (isSkip in listOf(false, true)) {
            val rig = largeBurstRig()
            rig.queueLarge(buffers = 1)
            rig.speaker.play()
            delay(RENDER_MS)
            val trackId = if (isSkip) 2L else 1L
            if (isSkip) rig.speaker.switchTo(trackId) else rig.speaker.seek()
            assertFalse(rig.outputs.single().isStarted)
            val sent = rig.queue(buffers = 7, trackId = trackId, rate = RATE, frames = BUFFER)
            delay(SETTLE_MS)

            rig.assertHeardInOnePiece(sent)
            rig.speaker.release()
        }
    }

    @Test
    fun `a stop before the start leaves nothing for the next play`() = runTest {
        val rig = largeBurstRig()
        rig.queueLarge(buffers = 1)
        rig.speaker.play()
        delay(RENDER_MS)
        rig.speaker.stop()
        delay(SETTLE_MS)
        assertFalse(rig.outputs.single().isStarted)
        assertTrue(rig.events.none { it is SpeakerEvent.Playing })

        val sent = rig.queueLarge(buffers = 7)
        rig.speaker.play()
        delay(SETTLE_MS)
        assertSameFrames(sent, rig.outputs.last().heard.take(sent.size))
        rig.speaker.release()
    }

    @Test
    fun `an output that can't start is reported and never as playing`() = runTest {
        for (buffers in listOf(1, 7)) {
            val rig = largeBurstRig()
            rig.stopOnError = true
            rig.onOpen = { it.refusesToStart = true }
            rig.queueLarge(buffers)
            rig.speaker.play()
            delay(SETTLE_MS)

            assertIs<SpeakerEvent.Error>(rig.events.first { it !is SpeakerEvent.Buffering })
            assertTrue(rig.events.none { it is SpeakerEvent.Playing }, "${rig.events}")
            rig.speaker.release()
        }
    }

    @Test
    fun `the queue is no longer once the output plays than it always was`() = runTest {
        val rig = largeBurstRig()
        rig.queueLarge(buffers = 8)
        rig.speaker.play()
        delay(1)

        // The output stands still while a write waits in real time, which then drops what found no room.
        val excess = 8 * BUFFER - 6 * LARGE_BURST - RealRing.STEADY_FRAMES
        assertTrue(rig.hatchet.formatted.any { "Dropping $excess frames" in it }, "${rig.hatchet.formatted}")
        rig.speaker.release()
    }

    @Test
    fun `playing is reported only once an output that was emptied in a pause plays again`() = runTest {
        val rig = largeBurstRig()
        rig.playAndPause()
        rig.events.clear()
        rig.speaker.seek {
            rig.queueLarge(buffers = 1)
            true
        }
        delay(MAX_WAIT_MS - 10)
        assertTrue(rig.outputs.single().isPaused, "more may come")
        assertTrue(rig.events.none { it is SpeakerEvent.Playing }, "${rig.events}")
        delay(20)
        assertFalse(rig.outputs.single().isPaused)
        assertEquals(1, rig.events.count { it is SpeakerEvent.Playing })
        rig.speaker.release()
    }

    @Test
    fun `an output that can't be reopened is never reported as playing`() = runTest {
        val rig = largeBurstRig()
        rig.stopOnError = true
        rig.playAndPause()
        rig.events.clear()
        rig.outputs.single().refusesToStart = true
        rig.outputs.single().disconnect()
        rig.queueLarge(buffers = 1)
        rig.speaker.play()
        delay(SETTLE_MS)

        assertEquals(1, rig.events.count { it is SpeakerEvent.Error })
        assertTrue(rig.events.none { it is SpeakerEvent.Playing }, "${rig.events}")
        rig.speaker.release()
    }

    @Test
    fun `playing is reported after a resume with or without a buffer that waits`() = runTest {
        for (pausesAtOnce in listOf(false, true)) {
            val rig = largeBurstRig()
            rig.playAndPause()
            rig.events.clear()
            rig.queueLarge(buffers = 1)
            rig.speaker.play()
            if (pausesAtOnce) {
                // The buffer was taken, but the output is still paused.
                rig.onNextTake = { launch { rig.speaker.pause() } }
                delay(LONG_PAUSE_MS)
                rig.speaker.play()
            }
            delay(SETTLE_MS)
            assertEquals(1, rig.events.count { it is SpeakerEvent.Playing }, "pausesAtOnce=$pausesAtOnce")
            rig.speaker.release()
        }
    }

    @Test
    fun `an output that takes long to start or reopen costs no audio`() = runTest {
        val rig = largeBurstRig(writeStallMs = SHORT_STALL_MS)
        rig.onOpen = { it.onStarting = { Thread.sleep(3 * SHORT_STALL_MS) } }
        rig.playAndPause()
        rig.outputs.single().disconnect()
        rig.queueLarge(buffers = 7)
        rig.speaker.play()
        delay(1)

        assertTrue(rig.hatchet.formatted.none { "Dropping" in it }, "${rig.hatchet.formatted}")
        rig.speaker.release()
    }

    @Test
    fun `small bursts leave more than usual in the queue until they are known`() = runTest {
        val rig = largeBurstRig(burst = SMALL_BURST)
        rig.queueLarge(buffers = 6)
        rig.speaker.play()
        delay(1)
        // The largest burst was assumed. The excess over the usual 4,096 frames takes 147 ms to play.
        assertEquals(11_136, 6 * BUFFER - rig.outputs.single().renderedFrames)

        rig.queue(buffers = 1, trackId = 2L, rate = 32_000, frames = BUFFER)
        while (rig.outputs.size < 2) delay(1)
        delay(1)
        assertTrue(rig.outputs.last().isStarted, "one buffer is enough for an output rebuilt for another rate")
        rig.speaker.release()
    }

    @Test
    fun `a play after a stop may be on a device with larger bursts`() = runTest {
        val rig = largeBurstRig(burst = SMALL_BURST)
        rig.queueLarge(buffers = 6)
        rig.speaker.play()
        delay(1)
        rig.speaker.stop()

        rig.burst = LARGE_BURST
        rig.queueLarge(buffers = 7)
        rig.speaker.play()
        delay(1)
        assertEquals(6 * LARGE_BURST, rig.outputs.last().renderedFrames)
        assertEquals(0, rig.outputs.last().silentFrames)
        rig.speaker.release()
    }

    @Test
    fun `a short last track is reported as playing while what follows it is still being discarded`() = runTest {
        val rig = largeBurstRig()
        rig.queueLarge(buffers = 1)
        rig.speaker.playOutTrack(1L)
        rig.queue(buffers = 3, trackId = 2L, rate = RATE, frames = BUFFER)
        var isReported = false
        // The track, the first buffer discarded, and the next.
        rig.onNextTake = {
            rig.onNextTake = { rig.onNextTake = { isReported = rig.events.any { it is SpeakerEvent.Playing } } }
        }
        rig.speaker.play()
        delay(SETTLE_MS)

        assertTrue(isReported, "a producer may go on for long")
        rig.speaker.release()
    }

    /** Plays for a moment with buffers enough, then pauses. Returns what was sent. */
    private suspend fun Rig.playAndPause(): List<Int> = playForAMoment().also { speaker.pause() }

    /** Plays for a moment with buffers enough, and leaves some audio in the speaker's queue. Returns what was sent. */
    private suspend fun Rig.playForAMoment(): List<Int> {
        val sent = queueLarge(buffers = 7)
        speaker.play()
        delay(BURST_MS + 1)
        return sent
    }

    /** Plays the last buffers there are for a moment, with small bursts, so that most of them are still queued when the
     *  device disconnects. Returns what was sent, and how much of it was heard. */
    private suspend fun Rig.playLastBuffersAndDisconnect(): Pair<List<Int>, Int> {
        val sent = queueLarge(buffers = 6)
        speaker.play()
        delay(BURST_MS + 1)
        val heard = outputs.single().heard.size
        outputs.single().disconnect()
        return sent to heard
    }

    private fun Rig.queueLarge(buffers: Int) = queue(buffers, rate = RATE, frames = BUFFER)

    /** Goes on sending as fast as it plays, since a full queue would hold up the test. Returns what was sent. */
    private suspend fun Rig.feed(buffers: Int = 4): List<Int> = List(buffers) {
        delay(BURST_MS)
        queueLarge(buffers = 1)
    }.flatten()

    private fun Rig.assertHeardInOnePiece(sent: List<Int>) =
        assertSameFrames(sent, outputs.single().heard.take(sent.size))

    /** After the [heardBefore] frames, what the closed stream held is lost. The rest of [sent] follows at once. */
    private fun Rig.assertRestInOnePiece(sent: List<Int>, heardBefore: Int) {
        val rest = outputs.single().heard.drop(heardBefore)
        assertTrue(rest.isNotEmpty(), "nothing more was heard; events: $events")
        val first = sent.indexOf(rest.first())
        assertTrue(first > 0, "starts with music")
        assertSameFrames(sent.drop(first), rest.take(sent.size - first))
    }

    /** Unlike `assertEquals`, says where they differ and not what the thousands of frames are. */
    private fun assertSameFrames(expected: List<Int>, actual: List<Int>) {
        val start = expected.indices.firstOrNull { actual.getOrNull(it) != expected[it] }
        val silent = start?.let { actual.drop(it).takeWhile { sample -> sample == 0 }.size }
        assertNull(start, "$silent frames of silence, or else other frames, after $start of ${expected.size}")
        assertEquals(expected.size, actual.size)
    }

    private fun TestScope.largeBurstRig(
        burst: Int = LARGE_BURST,
        writeStallMs: Long = STALL_MS,
        stopWhenDry: Boolean = false,
    ) = Rig(
        scope = this,
        stopWhenDry = stopWhenDry,
        ringFrames = RealRing.STEADY_FRAMES,
        writeStallMs = writeStallMs,
        tickMs = BURST_MS,
        framesPerTick = LARGE_BURST,
        burst = burst,
        fillsDeviceOnStart = true,
        startFillFrames = RealRing.START_FILL_FRAMES,
    )

    /** As in `RealSpeaker`, which is Android's. */
    private object RealRing {
        const val STEADY_FRAMES = 4_096
        const val START_FILL_FRAMES = 12_288
    }

    private companion object {
        const val RATE = 48_000
        const val BUFFER = 2_048
        const val LARGE_BURST = 1_922
        const val SMALL_BURST = 192
        const val BURST_MS = 40L

        /** A buffer comes this often from a source that renders at four times the speed it plays at. */
        const val RENDER_MS = 10L

        /** As long as the speaker waits for more before it starts. */
        const val MAX_WAIT_MS = 100L

        const val LISTENER_TIMEOUT_MS = 5_000L
    }
}
