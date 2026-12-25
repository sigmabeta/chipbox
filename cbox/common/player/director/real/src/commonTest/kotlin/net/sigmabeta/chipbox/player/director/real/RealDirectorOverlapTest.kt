package net.sigmabeta.chipbox.player.director.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.common.PlaybackErrorReason
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.generator.Generator
import net.sigmabeta.chipbox.player.generator.GeneratorEvent
import net.sigmabeta.chipbox.player.generator.fake.FakeGenerator
import net.sigmabeta.chipbox.player.speaker.Speaker
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent
import net.sigmabeta.chipbox.player.speaker.fake.FakeSpeaker

/**
 * Requests and events that arrive while the director is still busy with an earlier one: requests take
 * effect whole and in order, and an event from playback the user has left is not applied to what
 * replaced it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RealDirectorOverlapTest {

    // ---- queue edits during a skip ----

    @Test
    fun `a reorder during a skip keeps the queue on the track being loaded`() = runTest {
        val (harness, stopping) = slowGenerator()
        harness.startPlaying(1L, 2L, 3L)

        harness.request(SessionRequest.SkipForward)
        harness.request(SessionRequest.Reorder(fromIndex = 2, toIndex = 0))
        stopping.complete(Unit)

        assertEquals(listOf(3L, 1L, 2L), harness.setlist())
        harness.assertOnTrack(2L)
        harness.release()
    }

    @Test
    fun `removing the track a skip is moving to is a no-op`() = runTest {
        val (harness, stopping) = slowGenerator()
        harness.startPlaying(1L, 2L, 3L)

        harness.request(SessionRequest.SkipForward)
        harness.request(SessionRequest.RemoveTrack(1))
        stopping.complete(Unit)

        assertEquals(listOf(1L, 2L, 3L), harness.setlist(), "by its turn it is the current track, which stays")
        harness.assertOnTrack(2L)
        harness.release()
    }

    @Test
    fun `a shuffle toggle during a skip keeps the queue on the track being loaded`() = runTest {
        val (harness, stopping) = slowGenerator()
        harness.startPlaying(1L, 2L, 3L, 4L, 5L)

        harness.request(SessionRequest.SkipForward)
        harness.request(SessionRequest.SetShuffled(true))
        stopping.complete(Unit)

        harness.assertOnTrack(2L)
        harness.release()
    }

    @Test
    fun `shuffle turned on and off again before the list is read ends off`() = runTest {
        val harness = DirectorHarness(this)
        harness.request(SessionRequest.Start(listSession(SessionType.GAME)))
        val list = CompletableDeferred<Unit>()
        harness.library.onGetTracks = {
            list.await()
            harness.library.tracks
        }

        harness.request(SessionRequest.SetShuffled(true))
        harness.request(SessionRequest.SetShuffled(false))
        list.complete(Unit)

        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), harness.setlist())
        harness.release()
    }

    // ---- seeking once the generator has moved on ----

    @Test
    fun `a seek after the generator has moved on seeks in the track being heard`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)

        harness.request(SessionRequest.Seek(30_000L))
        assertEquals(30_000L, harness.playback().position)
        harness.load(1L)

        assertEquals(listOf(1L, 2L, 1L), harness.generator.startTrackCalls)
        assertEquals(listOf(30_000L), harness.generator.seekCalls)
        harness.assertOnTrack(1L)
        harness.emit(SpeakerEvent.Playing(30_000L))
        assertEquals(PlayerState.PLAYING, harness.state())
        harness.release()
    }

    @Test
    fun `a paused seek after the generator has moved on resumes in the track being heard`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.Pause)
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)

        harness.request(SessionRequest.Seek(30_000L))
        harness.load(1L)
        assertEquals(PlayerState.PAUSED, harness.state())
        harness.request(SessionRequest.Play)

        assertEquals(listOf(30_000L), harness.generator.seekCalls)
        harness.assertOnTrack(1L)
        harness.release()
    }

    @Test
    fun `play after a paused seek returns to that track when the generator has since moved on`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.Pause)
        harness.request(SessionRequest.Seek(30_000L))
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)

        harness.request(SessionRequest.Play)
        harness.load(1L)
        harness.emit(SpeakerEvent.Playing(30_000L))

        assertEquals(listOf(30_000L), harness.generator.seekCalls)
        harness.assertOnTrack(1L)
        assertEquals(PlayerState.PLAYING, harness.state())
        harness.release()
    }

    @Test
    fun `play after a paused seek stays in that track while the next one is still loading`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.Pause)
        harness.request(SessionRequest.Seek(30_000L))
        harness.emit(GeneratorEvent.TrackChange)
        harness.emit(GeneratorEvent.Loading(2L))

        harness.request(SessionRequest.Play)
        harness.load(1L)

        harness.assertOnTrack(1L)
        assertEquals(listOf(30_000L), harness.generator.seekCalls)
        harness.release()
    }

    @Test
    fun `a shuffle toggle while the next track loads ahead keeps the one being heard highlighted`() = runTest {
        val harness = DirectorHarness(this)
        harness.request(SessionRequest.Start(listSession(SessionType.GAME)))
        harness.load(1L)
        harness.emit(SpeakerEvent.Playing(0L))
        harness.emit(GeneratorEvent.TrackChange)

        harness.request(SessionRequest.SetShuffled(true))

        assertEquals(listOf(1L), harness.activeTrackIds())
        assertEquals(2L, harness.setlist()[harness.currentPosition()!!])
        harness.release()
    }

    @Test
    fun `a seek while the skipped-to track loads is applied once it has`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.SkipForward)

        harness.request(SessionRequest.Seek(30_000L))
        assertTrue(harness.generator.seekCalls.isEmpty(), "there is no source to seek in yet")
        harness.load(2L)

        assertEquals(listOf(30_000L), harness.generator.seekCalls)
        harness.release()
    }

    @Test
    fun `the old track still playing after a jump does not use up a seek in the new one`() = runTest {
        val (harness, stopping) = slowGenerator()
        harness.startPlaying(1L, 2L, position = 1)
        harness.emit(GeneratorEvent.TrackChange)
        harness.request(SessionRequest.SkipBack)

        harness.emit(SpeakerEvent.Playing(59_000L))
        assertEquals(PlayerState.BUFFERING, harness.state(), "track 1 isn't playing yet")
        harness.request(SessionRequest.Seek(30_000L))
        assertTrue(harness.generator.seekCalls.isEmpty(), "there is no source to seek in yet")
        stopping.complete(Unit)
        harness.load(1L)

        assertEquals(listOf(30_000L), harness.generator.seekCalls)
        harness.release()
    }

    @Test
    fun `a seek while the last track plays out loads it again`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L)
        harness.emit(GeneratorEvent.TrackChange)

        harness.request(SessionRequest.Seek(20_000L))
        harness.load(1L)
        harness.emit(SpeakerEvent.Playing(20_000L))

        assertEquals(listOf(1L, 1L), harness.generator.startTrackCalls, "the stopped generator has no source")
        assertEquals(listOf(20_000L), harness.generator.seekCalls)
        assertEquals(PlayerState.PLAYING, harness.state())
        harness.release()
    }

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

    /** The first of [ids] was just sought past its end, which the generator has yet to report. */
    private suspend fun TestScope.harnessAtTheEndOf(ids: List<Long>): DirectorHarness {
        val harness = DirectorHarness(this, queueingDispatcher = StandardTestDispatcher(testScheduler))
        runCurrent()
        harness.startPlayingQueued(*ids.toLongArray())
        harness.request(SessionRequest.Seek(90_000L))
        runCurrent()
        return harness
    }

    // ---- pause and play in quick succession ----

    @Test
    fun `play right after pause plays`() = runTest {
        val (harness, speaker) = slowSpeaker()
        harness.startPlaying(1L)

        harness.request(SessionRequest.Pause)
        harness.request(SessionRequest.Play)
        speaker.finishStopping()

        assertEquals(PlayerState.PLAYING, harness.state())
        assertTrue(speaker.isRunning, "PLAYING with the consume loop stopped is silence")
        harness.release()
    }

    @Test
    fun `focus regained right after it was lost plays`() = runTest {
        val (harness, speaker) = slowSpeaker()
        harness.startPlaying(1L)

        harness.request(SessionRequest.PauseTemporarily)
        harness.request(SessionRequest.ResumeFocus)
        speaker.finishStopping()

        assertEquals(PlayerState.PLAYING, harness.state())
        assertTrue(speaker.isRunning)
        harness.release()
    }

    @Test
    fun `play right after pausing the last track's tail plays it out`() = runTest {
        val (harness, speaker) = slowSpeaker()
        harness.startPlaying(1L)
        harness.emit(GeneratorEvent.TrackChange)

        harness.request(SessionRequest.Pause)
        harness.request(SessionRequest.Play)
        speaker.finishStopping()

        assertEquals(PlayerState.ENDING, harness.state())
        assertTrue(speaker.isRunning, "a tail that never drains never ends")
        harness.release()
    }

    @Test
    fun `pause right after play pauses`() = runTest {
        val (harness, speaker) = slowSpeaker()
        harness.startPlaying(1L)

        harness.request(SessionRequest.Pause)
        harness.request(SessionRequest.Play)
        harness.request(SessionRequest.Pause)
        speaker.finishStopping()

        assertEquals(PlayerState.PAUSED, harness.state())
        assertFalse(speaker.isRunning)
        harness.release()
    }

    @Test
    fun `a session started while stop is still stopping is not stopped by it`() = runTest {
        val generatorCalls = mutableListOf<String>()
        lateinit var speaker: LoopSpeaker
        val harness = DirectorHarness(
            scope = this,
            wrapGenerator = { LoggingGenerator(it, generatorCalls) },
            wrapSpeaker = { fake -> LoopSpeaker(fake).also { speaker = it } },
        )
        harness.startPlaying(1L)

        harness.request(SessionRequest.Stop)
        harness.request(SessionRequest.Start(setlistSession(listOf(2L))))
        speaker.finishStopping()
        assertEquals("start 2", generatorCalls.last(), "a stop after it leaves nothing playing")
        harness.load(2L)
        harness.emit(SpeakerEvent.Playing(0L))

        assertEquals(PlayerState.PLAYING, harness.state())
        harness.release()
    }

    // ---- events that were overtaken ----

    @Test
    fun `a late track change whose metadata fails leaves the session started meanwhile alone`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.emit(GeneratorEvent.Loading(2L))
        val reading = CompletableDeferred<Unit>()
        val read = harness.library.onGetTrack
        harness.library.onGetTrack = { id ->
            if (id == 2L) {
                reading.await()
                throw IllegalStateException("Failed to fetch")
            }
            read(id)
        }
        harness.emit(SpeakerEvent.TrackChange(2L))

        harness.request(SessionRequest.Start(setlistSession(listOf(5L))))
        reading.complete(Unit)
        harness.load(5L)
        harness.emit(SpeakerEvent.TrackChange(5L))
        harness.emit(SpeakerEvent.Playing(0L))

        assertEquals(PlayerState.PLAYING, harness.state())
        assertEquals(5L, harness.metadataTrackId())
        assertTrue(harness.errors.isEmpty())
        harness.release()
    }

    @Test
    fun `a track change reported just before a skip does not put the old track on screen`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, 3L)
        harness.request(SessionRequest.PlayPosition(2))
        harness.load(3L)

        harness.emit(SpeakerEvent.TrackChange(2L))

        assertEquals(1L, harness.metadataTrackId(), "track 3 is announced when it is heard")
        harness.emit(SpeakerEvent.TrackChange(3L))
        assertEquals(3L, harness.metadataTrackId())
        harness.release()
    }

    @Test
    fun `one network failure seen by both the director and the generator is one error`() = runTest {
        val harness = DirectorHarness(this)
        harness.library.onGetTrack = { throw IllegalStateException("Failed to fetch") }
        harness.request(SessionRequest.Start(setlistSession(listOf(1L, 2L))))

        harness.emit(GeneratorEvent.Loading(1L))
        harness.emit(GeneratorEvent.Error("Failed to fetch"))

        assertEquals(PlayerState.ERROR, harness.state())
        assertEquals(listOf(PlaybackErrorReason.METADATA_UNAVAILABLE), harness.errors.map { it.error.reason })
        assertEquals(listOf(1L), harness.generator.startTrackCalls, "the session has ended; nothing auto-advances")
        harness.release()
    }

    // ---- reads that never answer ----

    @Test
    fun `a metadata read that never answers becomes the metadata error`() = runTest {
        val harness = DirectorHarness(this)
        harness.library.onGetTrack = { awaitCancellation() }
        harness.request(SessionRequest.Start(setlistSession(listOf(1L))))
        harness.emit(GeneratorEvent.Loading(1L))

        harness.scheduler.advanceTimeBy(10_000L)
        assertEquals(PlayerState.BUFFERING, harness.state(), "a slow server is still given time")
        harness.scheduler.advanceUntilIdle()

        assertEquals(PlayerState.ERROR, harness.state())
        assertEquals(listOf(PlaybackErrorReason.METADATA_UNAVAILABLE), harness.errors.map { it.error.reason })
        harness.release()
    }

    @Test
    fun `a metadata read that never answers does not hold up the next track`() = runTest {
        val harness = DirectorHarness(this)
        val read = harness.library.onGetTrack
        harness.library.onGetTrack = { id -> if (id == 1L) awaitCancellation() else read(id) }
        harness.request(SessionRequest.Start(setlistSession(listOf(1L))))
        harness.emit(GeneratorEvent.Loading(1L))

        harness.startPlaying(2L)

        assertEquals(PlayerState.PLAYING, harness.state())
        harness.release()
    }

    @Test
    fun `a slow metadata read during playback is neither an error nor a stall`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, 3L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)
        val read = harness.library.onGetTrack
        harness.library.onGetTrack = { id -> read(id).also { delay(8_000L) } }

        harness.emit(SpeakerEvent.TrackChange(2L))
        harness.scheduler.advanceTimeBy(8_100L)
        harness.emit(SpeakerEvent.Playing(0L))

        assertEquals(2L, harness.metadataTrackId())
        assertEquals(PlayerState.PLAYING, harness.state())
        assertTrue(harness.errors.isEmpty())
        assertEquals(listOf(1L, 2L), harness.generator.startTrackCalls)
        harness.release()
    }

    @Test
    fun `sound goes on while the next track's metadata is read`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)
        harness.library.onGetTrack = { awaitCancellation() }

        // The real speaker writes a buffer only once its event is out, and its events queue is bounded.
        val sound = launch(UnconfinedTestDispatcher(testScheduler)) {
            harness.emit(SpeakerEvent.TrackChange(2L))
            repeat(BUFFERS_DURING_READ) { harness.emit(SpeakerEvent.Playing(it.toLong())) }
        }

        val isStillPlaying = sound.isCompleted
        sound.cancel()
        assertTrue(isStillPlaying, "the speaker is stuck behind the read")
        assertEquals(PlayerState.PLAYING, harness.state())
        harness.release()
    }

    @Test
    fun `pause and play during a slow metadata read is not a stall`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, 3L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)
        val read = harness.library.onGetTrack
        harness.library.onGetTrack = { id -> read(id).also { delay(8_000L) } }
        harness.emit(SpeakerEvent.TrackChange(2L))

        harness.request(SessionRequest.Pause)
        harness.request(SessionRequest.Play)
        harness.scheduler.advanceTimeBy(8_100L)

        assertEquals(listOf(1L, 2L), harness.generator.startTrackCalls)
        assertEquals(2L, harness.metadataTrackId())
        assertTrue(harness.errors.isEmpty())
        harness.release()
    }

    @Test
    fun `a pause during a metadata read does not start it over`() = runTest {
        val harness = DirectorHarness(this)
        var reads = 0
        harness.library.onGetTrack = {
            reads++
            awaitCancellation()
        }
        harness.request(SessionRequest.Start(setlistSession(listOf(1L))))
        harness.emit(GeneratorEvent.Loading(1L))
        harness.scheduler.advanceTimeBy(10_000L)

        harness.request(SessionRequest.Pause)
        harness.scheduler.advanceTimeBy(5_100L)

        assertEquals(1, reads)
        assertEquals(PlayerState.ERROR, harness.state(), "15 seconds in all")
        harness.release()
    }

    @Test
    fun `a slow read of a track since passed does not put it on screen`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, 3L)
        val read = harness.library.onGetTrack
        harness.library.onGetTrack = { id ->
            if (id == 2L) delay(8_000L)
            read(id)
        }
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)
        harness.emit(SpeakerEvent.TrackChange(2L))
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(3L)

        harness.emit(SpeakerEvent.TrackChange(3L))
        harness.scheduler.advanceTimeBy(1L)
        assertEquals(3L, harness.metadataTrackId())
        harness.scheduler.advanceTimeBy(10_000L)

        assertEquals(3L, harness.metadataTrackId())
        assertEquals(listOf(3L), harness.activeTrackIds())
        harness.release()
    }

    @Test
    fun `a list that never loads is an error after a minute`() = runTest {
        val harness = DirectorHarness(this)
        harness.library.onGetTracks = { awaitCancellation() }
        harness.request(SessionRequest.Start(listSession(SessionType.GAME)))

        harness.scheduler.advanceTimeBy(59_000L)
        assertTrue(harness.errors.isEmpty(), "a large list on a slow server is still given time")
        harness.scheduler.advanceTimeBy(1_100L)

        assertEquals(PlayerState.ERROR, harness.state())
        assertEquals(listOf(PlaybackErrorReason.NO_TRACK_TO_PLAY), harness.errors.map { it.error.reason })
        harness.release()
    }

    @Test
    fun `an underrun reported while the previous track loads after the tail does not end the session`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, position = 1)
        harness.emit(GeneratorEvent.TrackChange)
        assertEquals(PlayerState.ENDING, harness.state())

        harness.request(SessionRequest.SkipBack)
        harness.emit(SpeakerEvent.Buffering(0L))
        assertNotEquals(PlayerState.STOPPED, harness.state(), "the generator would be stopped with it")
        harness.load(1L)
        harness.emit(SpeakerEvent.Playing(0L))

        assertEquals(PlayerState.PLAYING, harness.state())
        harness.release()
    }

    // ---- play before a saved offset can be sought to ----

    @Test
    fun `play while a restored session loads plays it at the saved offset once loaded`() = runTest {
        val harness = DirectorHarness(this)
        harness.request(SessionRequest.Restore(setlistSession(listOf(1L)), positionMs = 30_000L))

        harness.request(SessionRequest.Play)
        harness.load(1L)
        harness.emit(SpeakerEvent.Playing(30_000L))

        assertEquals(PlayerState.PLAYING, harness.state())
        assertEquals(listOf(30_000L), harness.generator.seekCalls)
        harness.release()
    }

    @Test
    fun `play between a restored track's load and its first buffer keeps the saved offset`() = runTest {
        val harness = DirectorHarness(this)
        harness.request(SessionRequest.Restore(setlistSession(listOf(1L)), positionMs = 30_000L))
        harness.emit(GeneratorEvent.Loading(1L))

        harness.request(SessionRequest.Play)
        assertTrue(harness.generator.seekCalls.isEmpty(), "there is no source to seek in yet")
        harness.emit(GeneratorEvent.Emitting(producedMs = 100L, trackId = 1L))

        assertEquals(listOf(30_000L), harness.generator.seekCalls)
        harness.release()
    }

    @Test
    fun `play right after a paused seek in a finished track starts at the seek`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.request(SessionRequest.Pause)

        harness.request(SessionRequest.Seek(20_000L))
        harness.request(SessionRequest.Play)
        harness.load(1L)

        assertEquals(listOf(20_000L), harness.generator.seekCalls)
        assertEquals(PlayerState.BUFFERING, harness.state())
        harness.release()
    }

    // ---- skip-forward availability ----

    @Test
    fun `skip-forward follows the current track to the end of an unshuffled list`() = runTest {
        val harness = DirectorHarness(this)
        val shuffled = listSession(SessionType.GAME, shuffled = true)
            .copy(startingPosition = null, startingTrackId = 5L)
        harness.request(SessionRequest.Start(shuffled))
        harness.emit(GeneratorEvent.Loading(5L))

        harness.request(SessionRequest.SetShuffled(false))

        assertFalse(harness.playback().skipForwardAllowed, "track 5 is now the last")
        harness.release()
    }

    @Test
    fun `skip-forward follows the current track when it is moved to the end`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, 3L)
        assertTrue(harness.playback().skipForwardAllowed)

        harness.request(SessionRequest.Reorder(fromIndex = 0, toIndex = 2))

        assertFalse(harness.playback().skipForwardAllowed)
        harness.release()
    }

    private companion object {
        const val BUFFERS_DURING_READ = 200
    }

    private fun TestScope.slowGenerator(): Pair<DirectorHarness, CompletableDeferred<Unit>> {
        val stopping = CompletableDeferred<Unit>()
        return DirectorHarness(this, wrapGenerator = { SlowStopGenerator(it, stopping) }) to stopping
    }

    private fun TestScope.slowSpeaker(): Pair<DirectorHarness, LoopSpeaker> {
        lateinit var loop: LoopSpeaker
        val harness = DirectorHarness(this, wrapSpeaker = { fake -> LoopSpeaker(fake).also { loop = it } })
        return harness to loop
    }

    private class SlowStopGenerator(
        private val fake: FakeGenerator,
        private val stopping: CompletableDeferred<Unit>,
    ) : Generator by fake {
        override suspend fun stop() {
            fake.stop()
            stopping.await()
        }
    }

    private class LoggingGenerator(
        private val fake: FakeGenerator,
        private val calls: MutableList<String>,
    ) : Generator by fake {
        override suspend fun startTrack(trackId: Long) {
            calls += "start $trackId"
            fake.startTrack(trackId)
        }

        override suspend fun stop() {
            calls += "stop"
            fake.stop()
        }
    }

    /** A speaker with the real one's consume loop: play does nothing while the loop is still there,
     *  and stopping the loop takes until [finishStopping]. */
    private class LoopSpeaker(private val fake: FakeSpeaker) : Speaker by fake {
        private val stopping = CompletableDeferred<Unit>()
        var isRunning = false
            private set

        fun finishStopping() = stopping.complete(Unit)

        override fun play() {
            fake.play()
            isRunning = true
        }

        override suspend fun pause() {
            fake.pause()
            endLoop()
        }

        override suspend fun stop() {
            fake.stop()
            endLoop()
        }

        private suspend fun endLoop() {
            if (isRunning) stopping.await()
            isRunning = false
        }
    }

    // ---- a buffer still being written when the speaker is told to move ----

    @Test
    fun `a seek while a buffer is being written shows and keeps where it went`() = runTest {
        val (harness, writing) = harnessMidWrite()

        harness.request(SessionRequest.Seek(30_000L))
        runCurrent()
        writing.complete(Unit)
        runCurrent()

        assertEquals(30_000L, harness.playback().position)
        harness.request(SessionRequest.Pause)
        runCurrent()
        assertEquals(30_000L, harness.playback().position)
        harness.release()
    }

    @Test
    fun `a skip while a buffer is being written starts the next track at its beginning`() = runTest {
        val (harness, writing) = harnessMidWrite()

        harness.request(SessionRequest.SkipForward)
        runCurrent()
        harness.load(2L)
        runCurrent()
        writing.complete(Unit)
        runCurrent()

        assertEquals(0L, harness.playback().position)
        assertEquals(listOf(2L), harness.activeTrackIds())
        harness.release()
    }

    @Test
    fun `a stop while a buffer is being written stays stopped`() = runTest {
        val (harness, writing) = harnessMidWrite()

        harness.request(SessionRequest.Stop)
        runCurrent()
        writing.complete(Unit)
        runCurrent()

        assertEquals(PlayerState.STOPPED, harness.state())
        assertEquals(0L, harness.playback().position)
        harness.release()
    }

    @Test
    fun `what was reported as playing just before a seek isn't its target`() = runTest {
        val harness = DirectorHarness(this, queueingDispatcher = StandardTestDispatcher(testScheduler))
        runCurrent()
        harness.startPlayingQueued(1L)
        harness.speaker.currentPositionMsValue = 5_000L

        harness.request(SessionRequest.Seek(30_000L))
        harness.emit(SpeakerEvent.Playing(5_000L))
        runCurrent()

        assertEquals(30_000L, harness.playback().position)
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
    fun `a track change reported just before a seek still shows the track`() = runTest {
        val harness = DirectorHarness(this, queueingDispatcher = StandardTestDispatcher(testScheduler))
        runCurrent()
        harness.startPlayingQueued(1L, 2L)
        harness.request(SessionRequest.SkipForward)
        runCurrent()
        harness.load(2L)
        runCurrent()

        harness.request(SessionRequest.Seek(30_000L))
        harness.emit(SpeakerEvent.TrackChange(2L))
        runCurrent()

        assertEquals(2L, harness.metadataTrackId())
        harness.release()
    }

    /** Track 1 of two is playing at 5 s, and the consume loop is in the middle of a write. */
    private suspend fun TestScope.harnessMidWrite(): Pair<DirectorHarness, CompletableDeferred<Unit>> {
        val buffers = QueuedBuffers()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val harness = DirectorHarness(
            scope = this,
            queueingDispatcher = dispatcher,
            wrapSpeaker = { PlayingSpeaker(buffers, dispatcher, positionMs = 5_000L) },
        )
        runCurrent()
        harness.startPlayingQueued(1L, 2L)
        buffers.queue(trackId = 1L, frameIndex = 0L)
        runCurrent()
        assertEquals(5_000L, harness.playback().position)
        val writing = CompletableDeferred<Unit>()
        buffers.writing = writing
        buffers.queue(trackId = 1L, frameIndex = 2_048L)
        runCurrent()
        return harness to writing
    }

    /** [DirectorHarness.startPlaying] on a dispatcher that queues. */
    private suspend fun DirectorHarness.startPlayingQueued(vararg ids: Long) {
        request(SessionRequest.Start(setlistSession(ids.toList())))
        scheduler.runCurrent()
        load(ids.first())
        scheduler.runCurrent()
        emit(SpeakerEvent.Playing(0L))
        scheduler.runCurrent()
    }
}
