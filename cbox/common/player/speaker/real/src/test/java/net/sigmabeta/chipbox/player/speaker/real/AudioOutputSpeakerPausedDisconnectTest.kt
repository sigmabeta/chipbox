package net.sigmabeta.chipbox.player.speaker.real

import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent

/**
 * What [AudioOutputSpeaker] does when the audio device disconnects while playback is paused, or about to be, as when
 * headphones are pulled out: nothing is heard until playback is resumed, and then what the speaker still had queued.
 * Over the same [Rig] as [AudioOutputSpeakerPlayOutTest].
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class AudioOutputSpeakerPausedDisconnectTest {

    @Test
    fun `a disconnect in a pause plays nothing until the resume and then the rest`() = runTest {
        val rig = Rig(this)
        val sent = rig.playAndPause()
        val output = rig.outputs.single()
        val heard = output.heard.size
        output.disconnect()
        delay(LONG_PAUSE_MS)
        assertEquals(heard, output.heard.size, "frames heard while paused")

        rig.speaker.play()
        delay(SETTLE_MS)
        rig.assertHeardRest(sent, heard)
        assertTrue(rig.events.none { it is SpeakerEvent.Error })
        assertEquals(1, rig.outputs.size)
        assertEquals(1, rig.dryCount)
        assertEquals(0L, rig.silence?.shortfallFrames)
        assertEquals(sent.size * 1_000L / 44_100, rig.speaker.currentPositionMs())
        rig.speaker.release()
    }

    @Test
    fun `buffers that wait for a resume after a disconnect are heard without silence before them`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 2)
        rig.speaker.play()
        delay(IN_GAP_MS)
        rig.speaker.pause()
        val output = rig.outputs.single()
        val heard = output.heard.size
        output.disconnect()
        val sent = rig.queue(buffers = 3)
        rig.speaker.play()
        delay(SETTLE_MS)

        assertEquals(sent, output.heard.drop(heard).take(sent.size))
        assertEquals(0L, rig.silence?.shortfallFrames)
        rig.speaker.release()
    }

    @Test
    fun `a disconnect while a resume is due ends up playing`() = runTest {
        val rig = Rig(this)
        val sent = rig.playAndPause() + rig.queue(buffers = 2)
        val output = rig.outputs.single()
        val heard = output.heard.size
        rig.speaker.play()
        yield()
        assertTrue(output.isPaused)
        output.disconnect()
        delay(SETTLE_MS)

        rig.assertHeardRest(sent, heard)
        rig.speaker.release()
    }

    @Test
    fun `a disconnect after a pause and resume reopens the output at once`() = runTest {
        val rig = Rig(this)
        val sent = rig.playAndPause()
        rig.speaker.play()
        delay(TICK_MS)
        val output = rig.outputs.single()
        val heard = output.heard.size
        output.disconnect()
        delay(SETTLE_MS)

        rig.assertHeardRest(sent, heard)
        rig.speaker.release()
    }

    @Test
    fun `a disconnect in a pause that is reported only after the resume reopens the output at once`() = runTest {
        val rig = Rig(this)
        val sent = rig.playAndPause()
        val output = rig.outputs.single()
        val heard = output.heard.size
        output.unplug()
        rig.speaker.play()
        delay(TICK_MS)
        assertFalse(output.isPaused)
        assertEquals(heard, output.heard.size, "nothing is heard from the stream that failed")
        output.disconnect()
        delay(SETTLE_MS)

        rig.assertHeardRest(sent, heard)
        assertTrue(rig.events.none { it is SpeakerEvent.Error })
        rig.speaker.release()
    }

    @Test
    fun `a pause that takes back a resume after a disconnect stays silent`() = runTest {
        val rig = Rig(this)
        val sent = rig.playAndPause() + rig.queue(buffers = 2)
        val output = rig.outputs.single()
        val heard = output.heard.size
        output.disconnect()
        rig.speaker.play()
        yield()
        rig.speaker.pause()
        delay(LONG_PAUSE_MS)
        assertEquals(heard, output.heard.size, "frames heard while paused")

        rig.speaker.play()
        delay(SETTLE_MS)
        rig.assertHeardRest(sent, heard)
        rig.speaker.release()
    }

    @Test
    fun `a pause while the output reopens is not lost`() = runTest {
        val rig = Rig(this)
        rig.deliver()
        val output = rig.outputs.single()
        var pausing: Thread? = null
        output.onStarting = {
            output.onStarting = {}
            // The pause may have to wait for the reopening, so this can't wait for the pause.
            pausing = thread { runBlocking { rig.speaker.pause() } }.also { it.join(SHORT_STALL_MS) }
        }
        output.disconnect()
        checkNotNull(pausing).join()
        val heard = output.heard.size
        delay(LONG_PAUSE_MS)
        assertEquals(heard, output.heard.size, "frames heard while paused")

        rig.speaker.play()
        delay(SETTLE_MS)
        assertTrue(output.music.isNotEmpty())
        rig.speaker.release()
    }

    @Test
    fun `another disconnect while the resume reopens the output goes on playing`() = runTest {
        val rig = Rig(this)
        rig.playAndPause()
        val output = rig.outputs.single()
        output.disconnect()
        output.onStarted = {
            output.onStarted = {}
            // From the render thread of the new stream, which must not have to wait for the resume.
            val listener = thread { output.disconnect() }
            listener.join(LISTENER_TIMEOUT_MS)
            assertFalse(listener.isAlive, "the listener waits for the resume")
        }
        val sent = rig.queue(buffers = 3)
        rig.speaker.play()
        delay(SETTLE_MS)

        assertEquals(sent, output.music.takeLast(sent.size))
        assertTrue(rig.events.none { it is SpeakerEvent.Error })
        rig.speaker.release()
    }

    @Test
    fun `a second pause and disconnect behave like the first`() = runTest {
        val rig = Rig(this)
        val sent = rig.playAndPause() + rig.queue(buffers = 3)
        val output = rig.outputs.single()
        output.disconnect()
        rig.speaker.play()
        delay(TICK_MS + 1)
        rig.speaker.pause()
        val heard = output.heard.size
        output.disconnect()
        delay(LONG_PAUSE_MS)
        assertEquals(heard, output.heard.size, "frames heard while paused")

        rig.speaker.play()
        delay(SETTLE_MS)
        assertEquals(sent.takeLast(BUFFER_FRAMES), output.music.takeLast(BUFFER_FRAMES))
        rig.speaker.release()
    }

    @Test
    fun `an output that can't be reopened is reported on the resume and replaced by the next play`() = runTest {
        val rig = Rig(this)
        rig.stopOnError = true
        rig.playAndPause()
        val output = rig.outputs.single()
        output.refusesToStart = true
        output.disconnect()
        delay(LONG_PAUSE_MS)
        assertTrue(rig.events.none { it is SpeakerEvent.Error }, "nothing is wrong until it is needed")

        rig.speaker.play()
        delay(SETTLE_MS)
        val error = rig.events.filterIsInstance<SpeakerEvent.Error>().single()
        assertEquals("Audio output unavailable: no device", error.message)

        val _ = rig.speaker.seek()
        val sent = rig.queue(buffers = 3)
        delay(SETTLE_MS)
        assertEquals(2, rig.outputs.size)
        assertEquals(sent, rig.outputs.last().heard.take(sent.size))
        rig.speaker.release()
    }

    @Test
    fun `a seek or a skip in a pause after a disconnect plays only the target`() = runTest {
        for (isSkip in listOf(false, true)) {
            val rig = Rig(this)
            rig.playAndPause()
            val output = rig.outputs.single()
            val heard = output.heard.size
            output.disconnect()
            val trackId = if (isSkip) 2L else 1L
            if (isSkip) {
                rig.speaker.switchTo(trackId)
            } else {
                rig.speaker.seek {
                    delay(SETTLE_MS)
                    assertEquals(heard, output.heard.size, "a seek in a pause must not end it")
                    true
                }
            }
            // Less than the output asks for at once, so that silence comes after it if it is queued first.
            var sent = rig.queue(buffers = 1, trackId = trackId, frames = 100)
            delay(5)
            sent = sent + rig.queue(buffers = 3, trackId = trackId)
            delay(SETTLE_MS)

            val afterSilence = output.heard.drop(heard).dropWhile { it == 0 }
            assertEquals(sent, afterSilence.take(sent.size), "isSkip=$isSkip")
            assertEquals(0L, rig.silence?.shortfallFrames)
            rig.speaker.release()
        }
    }

    @Test
    fun `a skip that is paused again before its first buffer leaves the output closed`() = runTest {
        // As the director does for a skip in a pause. The consume loop has just started, or found no buffer.
        for (loopRunsMs in listOf(0L, SETTLE_MS)) {
            val rig = Rig(this)
            rig.playAndPause()
            val output = rig.outputs.single()
            val heard = output.heard.size
            output.refusesToStart = true
            output.disconnect()
            rig.speaker.switchTo(2L)
            yield()
            delay(loopRunsMs)
            rig.speaker.pause()
            delay(LONG_PAUSE_MS)
            assertTrue(rig.events.none { it is SpeakerEvent.Error }, "loopRunsMs=$loopRunsMs: ${rig.events}")

            // There is a device again by the time it is needed.
            output.refusesToStart = false
            val sent = rig.queue(buffers = 3, trackId = 2L)
            rig.speaker.play()
            delay(SETTLE_MS)
            assertEquals(sent, output.heard.drop(heard).dropWhile { it == 0 }.take(sent.size))
            assertEquals(1, rig.outputs.size)
            rig.speaker.release()
        }
    }

    @Test
    fun `an output that can't be reopened after a seek is reported when the first buffer comes`() = runTest {
        val rig = Rig(this)
        rig.stopOnError = true
        rig.playAndPause()
        val output = rig.outputs.single()
        output.refusesToStart = true
        output.disconnect()
        val _ = rig.speaker.seek()
        delay(SETTLE_MS)
        assertTrue(rig.events.none { it is SpeakerEvent.Error })
        rig.queue(buffers = 1)
        delay(SETTLE_MS)

        val error = rig.events.filterIsInstance<SpeakerEvent.Error>().single()
        assertEquals("Audio output unavailable: no device", error.message)
        rig.speaker.release()
    }

    @Test
    fun `a stop in a pause after a disconnect leaves nothing for the next play`() = runTest {
        val rig = Rig(this)
        rig.playAndPause()
        val output = rig.outputs.single()
        val heard = output.heard.size
        output.disconnect()
        rig.speaker.stop()
        assertFalse(output.isStarted)

        val sent = rig.queue(buffers = 3)
        rig.speaker.play()
        delay(SETTLE_MS)
        assertEquals(heard, output.heard.size)
        assertEquals(sent, rig.outputs.last().heard.take(sent.size))
        // The new output isn't paused, so a disconnect reopens it at once.
        rig.outputs.last().disconnect()
        assertTrue(rig.outputs.last().isStarted)
        rig.speaker.release()
    }

    @Test
    fun `a track at another rate after a disconnect in a pause follows the rest of the one before`() = runTest {
        val rig = Rig(this)
        val first = rig.playAndPause()
        val heard = rig.outputs.single().heard.size
        rig.outputs.single().disconnect()
        val second = rig.queue(buffers = 3, trackId = 2L, rate = 32_000)
        rig.speaker.play()
        delay(SETTLE_MS)

        rig.assertHeardRest(first, heard)
        assertEquals(second, rig.outputs[1].heard.take(second.size))
        rig.speaker.release()
    }

    @Test
    fun `a gap before a pause with a disconnect is counted for the stream it was in`() = runTest {
        val rig = Rig(this)
        rig.queue(buffers = 1)
        rig.speaker.play()
        delay(IN_GAP_MS)
        val output = rig.outputs.single()
        val gap = output.silentFrames
        assertTrue(gap > 0)
        rig.speaker.pause()
        output.disconnect()
        rig.queue(buffers = 1)
        rig.speaker.play()
        delay(REOPENED_MS)
        assertEquals(0, rig.dryCount)
        rig.speaker.stop()

        assertEquals(2, rig.silenceLines.size, "${rig.silenceLines}")
        assertTrue(": $gap frames not there" in rig.silenceLines.first(), "${rig.silenceLines}")
        assertEquals(0L, rig.silence?.shortfallFrames)
        rig.speaker.release()
    }

    @Test
    fun `a disconnect with only the output's own audio left leaves nothing to wait for`() = runTest {
        val rig = Rig(this, writeStallMs = SHORT_STALL_MS)
        rig.playUntilOnlyOutputHoldsAudio()
        rig.pauseDisconnectAndPlay()
        delay(SOON_MS)
        assertEquals(1, rig.dryCount, "what the closed stream held is lost, and nothing else was queued")

        delay(LONG_PAUSE_MS)
        // An output counts as hung in real time.
        Thread.sleep(2 * SHORT_STALL_MS)
        val sent = rig.queue(buffers = 3)
        delay(SETTLE_MS)
        assertTrue(rig.events.none { it is SpeakerEvent.Error }, "${rig.events}")
        assertEquals(1, rig.outputs.size)
        assertEquals(sent, rig.outputs.single().music.takeLast(sent.size))
        rig.speaker.release()
    }

    @Test
    fun `a track at another rate doesn't wait for an output that closed with the end of the one before`() = runTest {
        // Either the track comes in the pause, or it waited for the end already when the pause came.
        for (isHeldBefore in listOf(false, true)) {
            val rig = Rig(this)
            var second = emptyList<Int>()
            rig.playUntilOnlyOutputHoldsAudio {
                if (isHeldBefore) second = rig.queue(buffers = 3, trackId = 2L, rate = 32_000)
            }
            assertEquals(1, rig.outputs.size)
            rig.pauseDisconnectAndPlay {
                if (!isHeldBefore) second = rig.queue(buffers = 3, trackId = 2L, rate = 32_000)
            }
            delay(SOON_MS)

            assertEquals(2, rig.outputs.size, "isHeldBefore=$isHeldBefore")
            assertEquals(second, rig.outputs[1].heard.take(second.size))
            assertTrue(rig.events.none { it is SpeakerEvent.Error })
            rig.speaker.release()
        }
    }

    private suspend fun Rig.playUntilOnlyOutputHoldsAudio(thenQueue: () -> Unit = {}) {
        queue(buffers = 2)
        thenQueue()
        speaker.play()
        delay(IN_GAP_MS)
        assertEquals(0, outputs.single().silentFrames)
        assertEquals(0, dryCount)
    }

    private suspend fun Rig.pauseDisconnectAndPlay(beforePlay: () -> Unit = {}) {
        speaker.pause()
        outputs.single().disconnect()
        beforePlay()
        speaker.play()
    }

    /** Pauses with most of what was sent still in the speaker's queue. Returns what was sent. */
    private suspend fun Rig.playAndPause(): List<Int> {
        val sent = queue(buffers = 5)
        speaker.play()
        delay(TICK_MS + 1)
        speaker.pause()
        return sent
    }

    /** What the closed stream had rendered ahead is lost with it, as it is when playing. The rest follows at once. */
    private fun Rig.assertHeardRest(sent: List<Int>, heardBefore: Int) {
        val rest = sent.drop(heardBefore + RING_FRAMES + DEVICE_FRAMES)
        assertTrue(rest.isNotEmpty())
        assertEquals(sent.take(heardBefore) + rest, outputs.first().heard.take(heardBefore + rest.size))
    }

    private companion object {
        const val LISTENER_TIMEOUT_MS = 5_000L

        /** Just after the output reopens with less than it asks for, since no more came. */
        const val REOPENED_MS = 110L

        /** Less than the speaker gives an output that stands still. */
        const val SOON_MS = 500L
    }
}
