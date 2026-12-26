package net.sigmabeta.chipbox.player.speaker

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.chipbox.player.buffer.ProducerBufferManager
import net.sigmabeta.chipbox.player.buffer.real.RealBufferManager
import net.sigmabeta.sage.logging.BluntHatchet

/** What the consume loop does while the sink still has audio to play and there is nothing to add to it. */
@OptIn(ExperimentalCoroutinesApi::class)
class BaseSpeakerPlayOutTest {

    @Test
    fun `an empty queue is reported once the sink is dry`() = runTest {
        val speaker = newSpeaker()
        speaker.buffers.send(frameIndex = 0L)
        speaker.holdsAudio = true
        speaker.play()

        delay(1_000)
        assertEquals(0, speaker.dryCount)
        speaker.holdsAudio = false
        delay(10)
        assertEquals(1, speaker.dryCount)
        speaker.release()
    }

    @Test
    fun `a sink that never runs dry is given up on before the director blames the track`() = runTest {
        val speaker = newSpeaker()
        speaker.buffers.send(frameIndex = 0L)
        speaker.holdsAudio = true
        speaker.play()

        delay(2_900)
        assertEquals(0, speaker.dryCount)
        delay(200)
        assertEquals(1, speaker.dryCount)
        speaker.release()
    }

    @Test
    fun `a buffer that arrives while the sink plays on is played without a report`() = runTest {
        val speaker = newSpeaker()
        speaker.buffers.send(frameIndex = 0L)
        speaker.holdsAudio = true
        speaker.play()
        delay(100)

        speaker.buffers.send(frameIndex = 1L)
        delay(10)
        assertEquals(listOf(0L, 1L), speaker.played)
        assertEquals(0, speaker.dryCount)
        speaker.release()
    }

    @Test
    fun `a buffer the sink must be reopened for waits through a pause and is announced when played`() = runTest {
        val speaker = newSpeaker()
        speaker.buffers.send(frameIndex = 0L)
        speaker.holdsAudio = true
        speaker.play()
        speaker.buffers.send(trackId = 2L, frameIndex = 0L, rate = OTHER_RATE)
        delay(100)

        speaker.pause()
        speaker.play()
        delay(100)
        assertEquals(1, speaker.played.size)
        assertTrue(speaker.events.none { it is SpeakerEvent.TrackChange })

        speaker.holdsAudio = false
        delay(10)
        assertEquals(2, speaker.played.size)
        assertEquals(listOf<SpeakerEvent>(SpeakerEvent.TrackChange(2L)), speaker.trackChanges)
        speaker.release()
    }

    @Test
    fun `a stop discards the buffer that waited and gives back its array`() = runTest {
        val speaker = newSpeaker()
        speaker.buffers.send(frameIndex = 0L)
        speaker.holdsAudio = true
        speaker.play()
        speaker.buffers.send(trackId = 2L, frameIndex = 0L, rate = OTHER_RATE)
        delay(100)

        speaker.stop()
        val pool = speaker.buffers.debugInfo().value
        assertEquals(pool.capacity, pool.emptyArraysAvailable)
        speaker.holdsAudio = false
        speaker.play()
        delay(100)
        assertEquals(1, speaker.played.size)
        speaker.release()
    }

    @Test
    fun `a sink that is blocked while it plays out ends in one error and not as played`() = runTest {
        val speaker = newSpeaker()
        speaker.buffers.send(frameIndex = 0L)
        speaker.holdsAudio = true
        speaker.play()
        delay(100)

        speaker.positionMs = 1_500L
        speaker.isReady.value = false
        delay(10_000)
        val error = SpeakerEvent.Error("blocked", SpeakerErrorCause.Blocked(positionMs = 1_500L))
        assertEquals(listOf(SpeakerEvent.Starting, error), speaker.events.drop(1))
        speaker.release()
    }

    @Test
    fun `a sink that recovers from a short block plays the rest out`() = runTest {
        val speaker = newSpeaker()
        speaker.buffers.send(frameIndex = 0L)
        speaker.holdsAudio = true
        speaker.play()
        delay(100)

        speaker.isReady.value = false
        delay(READY_TIMEOUT_MS - 100)
        speaker.isReady.value = true
        // Longer than what the block left of the time a sink has to play out.
        delay(900)
        assertEquals(0, speaker.dryCount)

        speaker.holdsAudio = false
        delay(10)
        assertEquals(1, speaker.dryCount)
        assertTrue(speaker.events.none { it is SpeakerEvent.Error })
        speaker.release()
    }

    @Test
    fun `a sink that is blocked with everything played has finished`() = runTest {
        val speaker = newSpeaker()
        speaker.buffers.send(frameIndex = 0L)
        speaker.holdsAudio = true
        speaker.play()
        delay(102)

        speaker.isReady.value = false
        speaker.holdsAudio = false
        delay(10_000)
        assertEquals(1, speaker.dryCount)
        assertTrue(speaker.events.none { it is SpeakerEvent.Error })
        speaker.release()
    }

    // ---- playOutTrack ----

    @Test
    fun `nothing is played after the track to play out and its end is reported`() = runTest {
        // Another track, and the same one starting over; a later copy of the track doesn't bring it back.
        for (next in listOf(2L, 1L)) {
            val speaker = newSpeaker()
            speaker.play()
            speaker.buffers.send(frameIndex = 0L)
            speaker.playOutTrack(1L)
            val dryBefore = speaker.dryCount

            speaker.buffers.send(frameIndex = 1L)
            speaker.buffers.send(trackId = next, frameIndex = 0L)
            speaker.buffers.send(trackId = next, frameIndex = 1L)
            speaker.buffers.send(frameIndex = 0L)
            speaker.buffers.send(frameIndex = 1L)

            assertEquals(listOf(0L, 1L), speaker.played, "followed by $next")
            assertEquals(emptyList(), speaker.trackChanges)
            assertTrue(speaker.dryCount > dryBefore)
            speaker.release()
        }
    }

    @Test
    fun `a buffer that waits for the sink is discarded when it turns out to come after the last track`() = runTest {
        val speaker = newSpeaker()
        speaker.buffers.send(frameIndex = 0L)
        speaker.holdsAudio = true
        speaker.play()
        speaker.buffers.send(trackId = 2L, frameIndex = 0L, rate = OTHER_RATE)
        delay(100)

        speaker.playOutTrack(1L)
        speaker.pause()
        speaker.play()
        speaker.holdsAudio = false
        delay(10)

        assertEquals(1, speaker.played.size)
        assertEquals(emptyList(), speaker.trackChanges)
        val pool = speaker.buffers.debugInfo().value
        assertEquals(pool.capacity, pool.emptyArraysAvailable)
        speaker.release()
    }

    @Test
    fun `a track sought back to its start before it is to play out is still played`() = runTest {
        val speaker = newSpeaker()
        speaker.play()
        speaker.buffers.send(frameIndex = 0L)
        speaker.seek()
        speaker.pause()
        speaker.played.clear()

        speaker.playOutTrack(1L)
        speaker.buffers.send(frameIndex = 0L)
        speaker.buffers.send(frameIndex = 1L)
        speaker.buffers.send(frameIndex = 0L)
        speaker.buffers.send(frameIndex = 1L)
        speaker.play()

        assertEquals(listOf(0L, 1L), speaker.played, "once, and not again when it starts over")
        speaker.release()
    }

    @Test
    fun `a switch or a seek or a stop ends the playing out`() = runTest {
        val ways = listOf<suspend (HoldingSpeaker) -> Unit>(
            { it.switchTo(2L) },
            { it.seek() },
            {
                it.stop()
                it.play()
            },
        )
        for (way in ways) {
            val speaker = newSpeaker()
            speaker.play()
            speaker.buffers.send(frameIndex = 0L)
            speaker.playOutTrack(1L)
            speaker.buffers.send(trackId = 2L, frameIndex = 0L)
            assertEquals(1, speaker.played.size)

            way(speaker)
            speaker.buffers.send(trackId = 2L, frameIndex = 5L)

            assertEquals(listOf(0L, 5L), speaker.played)
            speaker.release()
        }
    }

    private suspend fun ProducerBufferManager.send(frameIndex: Long, trackId: Long = 1L, rate: Int = RATE) {
        // One pool for both rates, so that every array has somewhere to go back to.
        setSampleRate(RATE)
        sendAudioBuffer(
            AudioBuffer(trackId, rate, frameIndex, getNextEmptyBuffer(), fadeStartMs = 60_000L, fadeLengthMs = 0L),
        )
    }

    private fun TestScope.newSpeaker(): HoldingSpeaker {
        val speaker = HoldingSpeaker(RealBufferManager(BluntHatchet()), this)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            speaker.events().collect { speaker.events += it }
        }
        return speaker
    }

    private class HoldingSpeaker(
        val buffers: RealBufferManager,
        scope: TestScope,
    ) : BaseSpeaker(
        buffers,
        BluntHatchet(),
        UnconfinedTestDispatcher(scope.testScheduler),
        scope.testScheduler.timeSource,
    ) {
        val events = mutableListOf<SpeakerEvent>()
        val dryCount get() = events.count { it is SpeakerEvent.Buffering }
        val trackChanges get() = events.filter { it is SpeakerEvent.TrackChange }

        /** The frame index of every buffer played. */
        val played = mutableListOf<Long>()
        var holdsAudio = false
        val isReady = MutableStateFlow(true)
        var positionMs = 0L

        override fun isSinkReady(): Boolean = isReady.value

        override suspend fun awaitSinkReady(): Boolean {
            val ready = withTimeoutOrNull(READY_TIMEOUT_MS) { isReady.first { it } } != null
            if (!ready) emitBlocked("blocked")
            return ready
        }

        override fun readSinkPositionMs(): Long = positionMs

        override fun hasAudioToPlay(): Boolean = holdsAudio

        override fun mustPlayOutBefore(sampleRate: Int): Boolean = holdsAudio && sampleRate == OTHER_RATE

        override fun onAudioReceived(audio: AudioBuffer) {
            played += audio.frameIndex
        }

        override fun teardown() = Unit
    }

    private companion object {
        const val RATE = 44_100
        const val OTHER_RATE = 32_000
        const val READY_TIMEOUT_MS = 3_000L
    }
}
