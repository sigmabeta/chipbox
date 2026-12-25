package net.sigmabeta.chipbox.player.director.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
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

    @Test
    fun `previous after the queue played out goes to the start and then to the track before`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, position = 1)
        harness.speaker.currentPositionMsValue = 60_000L
        harness.emit(SpeakerEvent.Playing(60_000L))
        harness.emit(GeneratorEvent.TrackChange)
        harness.emit(SpeakerEvent.Buffering(60_000L))
        assertEquals(PlayerState.STOPPED, harness.state())

        harness.assertPreviousTwiceGoesBackTo(1L)
        harness.release()
    }

    @Test
    fun `previous after the output failed goes to the start and then to the track before`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, position = 1)
        harness.speaker.currentPositionMsValue = 10_000L
        harness.emit(SpeakerEvent.Error("the output stalled"))
        assertEquals(PlayerState.ERROR, harness.state())

        harness.assertPreviousTwiceGoesBackTo(1L)
        harness.release()
    }

    private suspend fun DirectorHarness.assertPreviousTwiceGoesBackTo(trackId: Long) {
        val endedIn = state()
        request(SessionRequest.SkipBack)
        assertEquals(0L, playback().position)
        assertEquals(endedIn, state())
        assertEquals(1, generator.startTrackCalls.size, "nothing starts yet")
        assertEquals(0, generator.seekCalls.size + speaker.seekCalls, "nothing is open to seek in")

        request(SessionRequest.SkipBack)
        assertOnTrack(trackId)
    }

    @Test
    fun `a seek after the end is answered with the start each time`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L)
        harness.request(SessionRequest.Stop)
        val positions = mutableListOf<Long>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            harness.director.playbackState().collect { positions += it.position }
        }
        positions.clear()

        // Whoever asked may show the target already, and has to be told that it isn't so.
        harness.request(SessionRequest.Seek(30_000L))
        harness.request(SessionRequest.Seek(40_000L))

        assertEquals(listOf(0L, 0L), positions)
        harness.release()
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
