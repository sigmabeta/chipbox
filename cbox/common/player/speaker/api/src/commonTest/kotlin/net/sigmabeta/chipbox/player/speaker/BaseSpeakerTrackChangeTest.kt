package net.sigmabeta.chipbox.player.speaker

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.chipbox.player.buffer.ConsumerBufferManager
import net.sigmabeta.sage.logging.BluntHatchet

/** When [BaseSpeaker] says it has crossed into a track, and what it plays around a seek. */
@OptIn(ExperimentalCoroutinesApi::class)
class BaseSpeakerTrackChangeTest {

    @Test
    fun `the same track starting over is a track change`() = runTest {
        val speaker = newSpeaker()
        speaker.play()

        speaker.buffers.queue(trackId = 1L, frameIndex = 0L)
        speaker.buffers.queue(trackId = 1L, frameIndex = 2_048L)
        assertEquals(emptyList(), speaker.trackChanges)
        speaker.buffers.queue(trackId = 1L, frameIndex = 0L)
        speaker.buffers.queue(trackId = 1L, frameIndex = 2_048L)

        assertEquals(listOf(1L), speaker.trackChanges)
        speaker.release()
    }

    @Test
    fun `a track starting right after a seek is a track change`() = runTest {
        // The speaker can't tell a seek back to the start from one past the end of a track that the
        // next copy of it follows. The director can.
        val speaker = newSpeaker()
        speaker.play()
        speaker.buffers.queue(trackId = 1L, frameIndex = 0L)
        speaker.buffers.queue(trackId = 1L, frameIndex = 2_048L)

        speaker.seek()
        speaker.buffers.queue(trackId = 1L, frameIndex = 0L)
        speaker.buffers.queue(trackId = 1L, frameIndex = 2_048L)

        assertEquals(listOf(1L), speaker.trackChanges)
        speaker.release()
    }

    @Test
    fun `a seek before the track switched to is heard still announces it`() = runTest {
        val speaker = newSpeaker()
        speaker.switchTo(2L)

        speaker.seek()
        speaker.buffers.queue(trackId = 2L, frameIndex = 2_048L)

        assertEquals(listOf(2L), speaker.trackChanges)
        speaker.release()
    }

    @Test
    fun `a seek within a track is not a track change`() = runTest {
        val speaker = newSpeaker()
        speaker.play()
        speaker.buffers.queue(trackId = 1L, frameIndex = 0L)

        speaker.seek()
        speaker.buffers.queue(trackId = 1L, frameIndex = 40_960L)

        assertEquals(emptyList(), speaker.trackChanges)
        speaker.release()
    }

    @Test
    fun `a seek past the end of a track switched to goes on with the next one`() = runTest {
        val speaker = newSpeaker()
        speaker.switchTo(2L)

        speaker.seek()
        speaker.buffers.queue(trackId = 3L, frameIndex = 0L)

        assertEquals(listOf(3L), speaker.trackChanges)
        speaker.release()
    }

    @Test
    fun `a seek past the end before anything was heard goes on with the next track`() = runTest {
        val speaker = newSpeaker()

        speaker.seek()
        speaker.buffers.queue(trackId = 2L, frameIndex = 0L)

        assertEquals(listOf(2L), speaker.trackChanges)
        speaker.release()
    }

    @Test
    fun `a buffer is reported as playing only once the sink has taken it`() = runTest {
        val speaker = newSpeaker()
        speaker.isBroken = true
        speaker.play()

        speaker.buffers.queue(trackId = 1L, frameIndex = 0L)

        assertEquals(SpeakerEvent.Error("no output"), speaker.events.first { it !is SpeakerEvent.Buffering })
        speaker.release()
    }

    @Test
    fun `each buffer played is reported with its track and the length that play has`() = runTest {
        val speaker = newSpeaker()
        speaker.play()

        speaker.buffers.queue(trackId = 1L, frameIndex = 0L)
        speaker.buffers.queue(trackId = 1L, frameIndex = 2_048L, lengthMs = 46_000L)
        speaker.buffers.queue(trackId = 2L, frameIndex = 0L, lengthMs = 90_000L)

        assertEquals(
            listOf(1L to 60_000L, 1L to 46_000L, 2L to 90_000L),
            speaker.events.filterIsInstance<SpeakerEvent.Playing>().map { it.trackId to it.trackLengthMs },
        )
        speaker.release()
    }

    // ---- seeks ----

    @Test
    fun `what the producer sends while it moves is played and what came before is not`() = runTest {
        val speaker = newSpeaker()
        val hasRoom = CompletableDeferred<Unit>()
        speaker.hasRoom = hasRoom
        speaker.play()
        speaker.buffers.queue(trackId = 1L, frameIndex = 2_048L)
        speaker.buffers.queue(trackId = 1L, frameIndex = 4_096L)
        assertEquals(listOf(2_048L), speaker.played, "the sink is full, so the other one stays queued")

        val hasMoved = speaker.seek {
            speaker.buffers.queue(trackId = 1L, frameIndex = 40_960L)
            speaker.buffers.queue(trackId = 1L, frameIndex = 43_008L)
            // A consume loop that was still there would go on now.
            hasRoom.complete(Unit)
            assertEquals(listOf(2_048L), speaker.played, "nothing is taken meanwhile")
            true
        }

        assertTrue(hasMoved)
        assertEquals(listOf(2_048L, 40_960L, 43_008L), speaker.played)
        speaker.release()
    }

    @Test
    fun `a seek that the producer doesn't make leaves the speaker stopped until play`() = runTest {
        val speaker = newSpeaker()
        speaker.play()

        assertFalse(speaker.seek { false })
        speaker.buffers.queue(trackId = 1L, frameIndex = 0L)
        assertEquals(emptyList(), speaker.played)
        assertEquals(0, speaker.flushes)

        speaker.play()
        assertEquals(listOf(0L), speaker.played)
        speaker.release()
    }

    private fun TestScope.newSpeaker(): RecordingSpeaker {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val speaker = RecordingSpeaker(QueuedBuffers(), dispatcher)
        backgroundScope.launch(dispatcher) {
            speaker.events().collect { speaker.events += it }
        }
        return speaker
    }

    private class RecordingSpeaker(
        val buffers: QueuedBuffers,
        dispatcher: CoroutineDispatcher,
    ) : BaseSpeaker(buffers, BluntHatchet(), dispatcher) {
        val events = mutableListOf<SpeakerEvent>()
        val trackChanges get() = events.filterIsInstance<SpeakerEvent.TrackChange>().map { it.trackId }
        var isBroken = false

        /** The first frame of each buffer that was played. */
        val played = mutableListOf<Long>()
        var flushes = 0
            private set

        /** The sink is full after each buffer until this is completed. */
        var hasRoom = CompletableDeferred(Unit)

        override suspend fun awaitSinkCapacity() = hasRoom.await()

        override fun flushSink() {
            flushes++
        }

        override fun onAudioReceived(audio: AudioBuffer) {
            played += audio.frameIndex
            if (isBroken) emitError("no output")
        }

        override fun teardown() = Unit
    }

    private class QueuedBuffers : ConsumerBufferManager {
        private val full = Channel<AudioBuffer>(Channel.UNLIMITED)

        suspend fun queue(trackId: Long, frameIndex: Long, lengthMs: Long = 60_000L) = full.send(
            AudioBuffer(
                trackId = trackId,
                sampleRate = 44_100,
                frameIndex = frameIndex,
                data = ShortArray(4),
                fadeStartMs = lengthMs,
                fadeLengthMs = 0L,
            ),
        )

        override fun checkForNextAudioBuffer(): AudioBuffer? = full.tryReceive().getOrNull()

        override suspend fun waitForNextAudioBuffer(): AudioBuffer = full.receive()

        override suspend fun recycleShortArray(data: ShortArray) = Unit

        override suspend fun drain() {
            while (full.tryReceive().isSuccess) {
                // draining
            }
        }
    }
}
