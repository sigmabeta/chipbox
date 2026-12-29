package net.sigmabeta.chipbox.player.director.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.common.RepeatMode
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
                    override suspend fun seek(moveProducer: suspend () -> Boolean): Boolean {
                        writing.complete(Unit)
                        return speaker.seek(moveProducer)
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

    @Test
    fun `a track that starts over after a seek past its end is at its beginning`() = runTest {
        for (mode in listOf(RepeatMode.ONE, RepeatMode.ALL)) {
            val harness = DirectorHarness(this)
            harness.startPlaying(1L)
            harness.request(SessionRequest.SetRepeatMode(mode))
            harness.request(SessionRequest.Seek(60_000L))
            harness.emit(GeneratorEvent.TrackChange)
            harness.load(1L)
            harness.emit(SpeakerEvent.TrackChange(1L))

            harness.request(SessionRequest.Pause)

            assertEquals(0L, harness.playback().position, "repeat $mode")
            harness.release()
        }
    }

    // ---- a queue change while a seek waits for the track to load ----

    @Test
    fun `repeat turned off keeps a seek in the track that starts over`() = runTest {
        for ((ids, mode) in listOf(longArrayOf(1L, 2L) to RepeatMode.ONE, longArrayOf(1L) to RepeatMode.ALL)) {
            val harness = DirectorHarness(this)
            harness.startPlaying(*ids)
            harness.request(SessionRequest.SetRepeatMode(mode))
            harness.emit(GeneratorEvent.TrackChange)
            harness.request(SessionRequest.Seek(10_000L))

            harness.request(SessionRequest.SetRepeatMode(RepeatMode.OFF))
            harness.emit(SpeakerEvent.Buffering(0L))

            harness.assertReloadsFirstTrackAt10Seconds()
            harness.release()
        }
    }

    @Test
    fun `repeat turned off keeps a paused seek before and after play`() = runTest {
        for (playFirst in listOf(true, false)) {
            val harness = DirectorHarness(this)
            harness.startPlaying(1L, 2L)
            harness.request(SessionRequest.SetRepeatMode(RepeatMode.ONE))
            harness.request(SessionRequest.Pause)
            harness.emit(GeneratorEvent.TrackChange)
            harness.request(SessionRequest.Seek(10_000L))

            if (playFirst) harness.request(SessionRequest.Play)
            harness.request(SessionRequest.SetRepeatMode(RepeatMode.OFF))
            assertEquals(10_000L, harness.playback().position)
            if (!playFirst) {
                assertEquals(PlayerState.PAUSED, harness.state())
                harness.request(SessionRequest.Play)
            }

            harness.assertReloadsFirstTrackAt10Seconds()
            harness.release()
        }
    }

    private suspend fun DirectorHarness.assertReloadsFirstTrackAt10Seconds() {
        assertEquals(PlayerState.BUFFERING, state())
        assertEquals(listOf(1L, 1L, 1L), generator.startTrackCalls)
        load(1L)
        emit(SpeakerEvent.Playing(10_000L))
        assertEquals(listOf(10_000L), generator.seekCalls)
        assertEquals(PlayerState.PLAYING, state())
        assertOnTrack(1L)
    }

    @Test
    fun `resuming at the end of a track doesn't highlight a later copy of it`() = runTest {
        val harness = DirectorHarness(this)
        val session = setlistSession(listOf(1L, 2L, 1L))
        harness.request(SessionRequest.Restore(session, positionMs = 59_700L))
        harness.load(1L)
        harness.request(SessionRequest.Play)
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)

        harness.emit(SpeakerEvent.TrackChange(1L))
        assertEquals(listOf(true, false, false), harness.director.setlistState().first().map { it.active })

        harness.emit(SpeakerEvent.Playing(59_700L))
        harness.emit(SpeakerEvent.TrackChange(2L))
        harness.assertOnTrack(2L)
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
