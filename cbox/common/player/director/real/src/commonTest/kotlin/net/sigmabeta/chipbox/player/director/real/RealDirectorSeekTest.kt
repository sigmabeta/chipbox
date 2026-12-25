package net.sigmabeta.chipbox.player.director.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.generator.GeneratorEvent
import net.sigmabeta.chipbox.player.speaker.Speaker
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent

/** Seeks that cross with what the generator and the speaker report of the audio before them. */
@OptIn(ExperimentalCoroutinesApi::class)
class RealDirectorSeekTest {

    @Test
    fun `a seek back right after one past the end stays on the track`() = runTest {
        val harness = harnessAtTheEndOf(listOf(1L, 2L))

        harness.request(SessionRequest.Seek(30_000L))
        harness.emit(GeneratorEvent.TrackChange)
        runCurrent()
        harness.load(1L)
        runCurrent()

        harness.assertOnTrack(1L)
        assertEquals(30_000L, harness.generator.seekCalls.last())
        assertEquals(30_000L, harness.playback().position)
        harness.emit(SpeakerEvent.Playing(30_000L))
        runCurrent()
        assertEquals(PlayerState.PLAYING, harness.state())
        harness.release()
    }

    @Test
    fun `a seek back right after one past the end of the last track does not stop`() = runTest {
        val harness = harnessAtTheEndOf(listOf(1L))
        harness.emit(SpeakerEvent.Buffering(0L))
        runCurrent()

        harness.request(SessionRequest.Seek(30_000L))
        harness.emit(GeneratorEvent.TrackChange)
        runCurrent()
        harness.load(1L)
        runCurrent()
        harness.emit(SpeakerEvent.Playing(30_000L))
        runCurrent()

        assertEquals(PlayerState.PLAYING, harness.state())
        assertEquals(30_000L, harness.generator.seekCalls.last())
        harness.release()
    }

    @Test
    fun `what the speaker plays while it is told to seek isn't the target`() = runTest {
        val buffers = QueuedBuffers()
        val writing = CompletableDeferred<Unit>()
        // The speaker has a thread of its own: here, it runs in the middle of the director's call.
        val speaker = PlayingSpeaker(buffers, UnconfinedTestDispatcher(testScheduler), positionMs = 5_000L)
        val harness = DirectorHarness(
            scope = this,
            queueingDispatcher = StandardTestDispatcher(testScheduler),
            wrapSpeaker = {
                object : Speaker by speaker {
                    override suspend fun seek() {
                        writing.complete(Unit)
                        speaker.seek()
                    }
                }
            },
        )
        runCurrent()
        harness.startPlayingQueued(1L)
        buffers.writing = writing
        buffers.queue(trackId = 1L, frameIndex = 2_048L)
        runCurrent()

        harness.request(SessionRequest.Seek(30_000L))
        runCurrent()

        assertEquals(30_000L, harness.playback().position)
        harness.release()
        speaker.release()
    }

    /** The first of [ids] was just sought past its end, which the generator has yet to report. */
    private suspend fun TestScope.harnessAtTheEndOf(ids: List<Long>): DirectorHarness {
        val harness = DirectorHarness(this, queueingDispatcher = StandardTestDispatcher(testScheduler))
        runCurrent()
        harness.startPlayingQueued(*ids.toLongArray())
        harness.request(SessionRequest.Seek(90_000L))
        runCurrent()
        return harness
    }
}
