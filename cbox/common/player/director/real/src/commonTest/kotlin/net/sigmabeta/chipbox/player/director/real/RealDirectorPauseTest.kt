package net.sigmabeta.chipbox.player.director.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.generator.Generator
import net.sigmabeta.chipbox.player.generator.GeneratorEvent
import net.sigmabeta.chipbox.player.generator.fake.FakeGenerator
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent

/**
 * Only the user's play, or regained audio focus after a focus-loss pause, may leave PAUSED: no
 * event from the pipeline and no work that was already under way when the pause came.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RealDirectorPauseTest {

    // ---- pausing while something is loading ----

    @Test
    fun `a pause after a skip holds when the next track loads`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.SkipForward)

        harness.request(SessionRequest.Pause)
        val speakerPlays = harness.speaker.playCalls
        harness.load(2L)

        assertEquals(PlayerState.PAUSED, harness.state())
        assertEquals(speakerPlays, harness.speaker.playCalls, "the speaker stays paused")
        assertEquals(2L, harness.metadataTrackId(), "the paused track is the one on screen")

        harness.request(SessionRequest.Play)
        assertEquals(PlayerState.PLAYING, harness.state())
        assertEquals(speakerPlays + 1, harness.speaker.playCalls)
        harness.release()
    }

    @Test
    fun `a focus loss after a skip holds until focus returns`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.SkipForward)

        harness.request(SessionRequest.PauseTemporarily)
        harness.load(2L)
        assertEquals(PlayerState.PAUSED, harness.state())

        harness.request(SessionRequest.ResumeFocus)
        assertEquals(PlayerState.PLAYING, harness.state())
        harness.release()
    }

    @Test
    fun `a pause while the skip is still stopping the old track holds`() = runTest {
        val stopping = CompletableDeferred<Unit>()
        val harness = DirectorHarness(this, wrapGenerator = { SlowStopGenerator(it, stopping) })
        harness.startPlaying(1L, 2L)

        harness.request(SessionRequest.SkipForward)
        harness.request(SessionRequest.Pause)
        val speakerPauses = harness.speaker.pauseCalls
        stopping.complete(Unit)
        harness.load(2L)

        assertEquals(PlayerState.PAUSED, harness.state())
        assertEquals(1, harness.currentPosition(), "the skip itself still happens")
        assertTrue(harness.speaker.pauseCalls > speakerPauses, "the cut-over restarts the speaker; pause it again")
        harness.release()
    }

    @Test
    fun `a pause while the loading track's metadata is read holds`() = runTest {
        val harness = DirectorHarness(this)
        val metadata = CompletableDeferred<Unit>()
        val read = harness.library.onGetTrack
        harness.library.onGetTrack = { id ->
            metadata.await()
            read(id)
        }
        harness.request(SessionRequest.Start(setlistSession(listOf(1L))))
        harness.emit(GeneratorEvent.Loading(1L))

        harness.request(SessionRequest.Pause)
        metadata.complete(Unit)
        harness.emit(GeneratorEvent.Emitting(producedMs = 100L, trackId = 1L))

        assertEquals(PlayerState.PAUSED, harness.state())
        assertEquals(0, harness.speaker.playCalls)
        harness.release()
    }

    @Test
    fun `a pause while Shuffle All loads its list holds until play`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L)
        val list = harness.holdTracks()
        harness.request(SessionRequest.Start(listSession(SessionType.GAME, shuffled = true)))

        harness.request(SessionRequest.Pause)
        list.complete(Unit)
        val first = harness.setlist().first()
        harness.load(first)

        assertEquals(PlayerState.PAUSED, harness.state())
        assertEquals(first, harness.metadataTrackId())

        harness.request(SessionRequest.Play)
        assertEquals(PlayerState.PLAYING, harness.state())
        harness.release()
    }

    @Test
    fun `a pause while the very first session loads its list holds until play`() = runTest {
        val harness = DirectorHarness(this)
        val list = harness.holdTracks()
        harness.request(SessionRequest.Start(listSession(SessionType.GAME)))

        harness.request(SessionRequest.Pause)
        list.complete(Unit)
        harness.load(1L)

        assertEquals(PlayerState.PAUSED, harness.state())
        assertEquals(0, harness.speaker.playCalls)
        harness.release()
    }

    @Test
    fun `play after a pause while the list loads plays the new session`() = runTest {
        val harness = DirectorHarness(this)
        val list = harness.holdTracks()
        harness.request(SessionRequest.Start(listSession(SessionType.GAME)))
        harness.request(SessionRequest.Pause)

        harness.request(SessionRequest.Play)
        list.complete(Unit)
        harness.load(1L)
        harness.emit(SpeakerEvent.Playing(0L))

        assertEquals(PlayerState.PLAYING, harness.state())
        assertEquals(1L, harness.metadataTrackId())
        assertTrue(harness.speaker.playCalls >= 1)
        harness.release()
    }

    @Test
    fun `starting a session while paused plays it`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L)
        harness.request(SessionRequest.Pause)

        harness.startPlaying(2L)

        assertEquals(PlayerState.PLAYING, harness.state())
        assertEquals(2L, harness.metadataTrackId())
        harness.release()
    }

    // ---- what the pipeline does while paused ----

    @Test
    fun `a track that ends while paused queues the next one silently`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.Pause)
        val speakerPlays = harness.speaker.playCalls

        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)

        assertEquals(PlayerState.PAUSED, harness.state())
        assertEquals(speakerPlays, harness.speaker.playCalls)
        assertEquals(listOf(1L, 2L), harness.generator.startTrackCalls, "it is still loaded ahead")
        assertEquals(1L, harness.metadataTrackId(), "the end of track 1 is still to be heard")
        harness.release()
    }

    @Test
    fun `a track that fails while paused moves on silently`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.Pause)
        val speakerPlays = harness.speaker.playCalls
        val speakerPauses = harness.speaker.pauseCalls

        harness.emit(GeneratorEvent.Error("emulator crashed"))
        harness.load(2L)

        assertEquals(PlayerState.PAUSED, harness.state())
        assertEquals(speakerPlays, harness.speaker.playCalls)
        assertTrue(harness.speaker.pauseCalls > speakerPauses, "the cut-over restarts the speaker; pause it again")
        assertEquals(2L, harness.metadataTrackId())
        harness.release()
    }

    @Test
    fun `the last track ending while paused stays paused and plays out on play`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L)
        harness.request(SessionRequest.Pause)

        harness.emit(GeneratorEvent.TrackChange)
        assertEquals(PlayerState.PAUSED, harness.state())

        harness.request(SessionRequest.Play)
        harness.assertPlaysOutTheTail()
        harness.release()
    }

    @Test
    fun `skipping while paused moves to the next track and stays paused`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.speaker.currentPositionMsValue = 30_000L
        harness.request(SessionRequest.Pause)

        harness.request(SessionRequest.SkipForward)
        harness.load(2L)

        assertEquals(PlayerState.PAUSED, harness.state())
        assertEquals(2L, harness.metadataTrackId())
        assertEquals(0L, harness.playback().position, "track 1's position isn't track 2's")
        harness.release()
    }

    @Test
    fun `skipping back to the start while paused stays paused`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L)
        harness.request(SessionRequest.Pause)

        harness.request(SessionRequest.SkipBack)

        assertEquals(PlayerState.PAUSED, harness.state())
        assertEquals(0, harness.speaker.seekCalls, "a speaker seek starts the consume loop")
        harness.request(SessionRequest.Play)
        assertEquals(listOf(0L), harness.generator.seekCalls)
        harness.release()
    }

    @Test
    fun `picking a queued track while paused plays it`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.Pause)

        harness.request(SessionRequest.PlayPosition(1))
        harness.load(2L)
        harness.emit(SpeakerEvent.Playing(10L))

        assertEquals(PlayerState.PLAYING, harness.state())
        assertEquals(2L, harness.metadataTrackId())
        harness.release()
    }

    // ---- audio focus ----

    @Test
    fun `focus coming back does not undo the user's pause`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L)
        harness.request(SessionRequest.Pause)
        val speakerPlays = harness.speaker.playCalls

        harness.request(SessionRequest.PauseTemporarily)
        harness.request(SessionRequest.ResumeFocus)

        assertEquals(PlayerState.PAUSED, harness.state())
        assertEquals(speakerPlays, harness.speaker.playCalls)
        harness.release()
    }

    @Test
    fun `the user's pause during a focus loss outlasts it`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L)

        harness.request(SessionRequest.PauseTemporarily)
        harness.request(SessionRequest.Pause)
        harness.request(SessionRequest.ResumeFocus)

        assertEquals(PlayerState.PAUSED, harness.state())
        harness.release()
    }

    // ---- pausing with nothing left to render ----

    @Test
    fun `pausing while the last track plays out resumes the tail`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L)
        harness.emit(GeneratorEvent.TrackChange)
        assertEquals(PlayerState.ENDING, harness.state())

        harness.request(SessionRequest.Pause)
        assertEquals(PlayerState.PAUSED, harness.state())
        harness.request(SessionRequest.Play)

        harness.assertPlaysOutTheTail()
        harness.release()
    }

    @Test
    fun `seeking in a paused track that has finished rendering loads it again`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.request(SessionRequest.Pause)

        harness.request(SessionRequest.Seek(20_000L))
        harness.load(1L)

        assertEquals(listOf(1L, 1L), harness.generator.startTrackCalls, "a stopped generator has nothing to seek in")
        assertEquals(PlayerState.PAUSED, harness.state())
        assertEquals(20_000L, harness.playback().position)

        harness.request(SessionRequest.Play)
        assertEquals(listOf(20_000L), harness.generator.seekCalls)
        assertEquals(PlayerState.PLAYING, harness.state())
        harness.release()
    }

    @Test
    fun `pausing after playback stopped leaves play able to restart the track`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L)
        harness.request(SessionRequest.Stop)

        harness.request(SessionRequest.Pause)
        assertEquals(PlayerState.STOPPED, harness.state())

        harness.request(SessionRequest.Play)
        assertEquals(listOf(1L, 1L), harness.generator.startTrackCalls)
        harness.release()
    }

    @Test
    fun `a pause between play and the restarted track loading holds`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L)
        harness.request(SessionRequest.Stop)
        harness.request(SessionRequest.Play)
        val speakerPlays = harness.speaker.playCalls

        harness.request(SessionRequest.Pause)
        harness.load(1L)

        assertEquals(PlayerState.PAUSED, harness.state())
        assertEquals(speakerPlays, harness.speaker.playCalls)
        harness.release()
    }

    // ---- a restored session that is still loading ----

    @Test
    fun `skipping forward while a restored session loads stays paused`() = runTest {
        val harness = DirectorHarness(this)
        harness.request(SessionRequest.Restore(setlistSession(listOf(1L, 2L, 3L), 1), positionMs = 30_000L))

        harness.request(SessionRequest.SkipForward)
        harness.load(3L)

        harness.assertWaitsPausedOn(3L)
        harness.release()
    }

    @Test
    fun `skipping back while a restored session loads stays paused`() = runTest {
        val harness = DirectorHarness(this)
        harness.request(SessionRequest.Restore(setlistSession(listOf(1L, 2L, 3L), 1), positionMs = 1_000L))

        harness.request(SessionRequest.SkipBack)
        harness.load(1L)

        harness.assertWaitsPausedOn(1L)
        harness.release()
    }

    @Test
    fun `focus lost and regained while a restored session loads doesn't play it`() = runTest {
        val harness = DirectorHarness(this)
        harness.request(SessionRequest.Restore(setlistSession(listOf(1L)), positionMs = 30_000L))

        harness.request(SessionRequest.PauseTemporarily)
        harness.load(1L)
        harness.request(SessionRequest.ResumeFocus)

        assertEquals(PlayerState.PAUSED, harness.state())
        assertEquals(0, harness.speaker.playCalls)
        assertEquals(30_000L, harness.playback().position)
        harness.release()
    }

    @Test
    fun `a pause before a track skipped to is heard shows that track`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.SkipForward)
        harness.load(2L)

        harness.request(SessionRequest.Pause)

        assertEquals(PlayerState.PAUSED, harness.state())
        assertEquals(2L, harness.metadataTrackId())
        harness.release()
    }

    @Test
    fun `focus coming back with nothing playing doesn't start the speaker`() = runTest {
        val harness = DirectorHarness(this)
        harness.request(SessionRequest.ResumeFocus)
        assertEquals(0, harness.speaker.playCalls)
        harness.startPlaying(1L)
        harness.request(SessionRequest.Stop)
        val playCalls = harness.speaker.playCalls

        harness.request(SessionRequest.ResumeFocus)

        assertEquals(playCalls, harness.speaker.playCalls)
        harness.release()
    }

    @Test
    fun `picking a queued track while a restored session loads plays it`() = runTest {
        val harness = DirectorHarness(this)
        harness.request(SessionRequest.Restore(setlistSession(listOf(1L, 2L, 3L), 1), positionMs = 30_000L))

        harness.request(SessionRequest.PlayPosition(2))
        harness.load(3L)
        harness.emit(SpeakerEvent.Playing(0L))

        assertEquals(PlayerState.PLAYING, harness.state())
        assertEquals(3L, harness.metadataTrackId())
        harness.release()
    }

    private suspend fun DirectorHarness.assertWaitsPausedOn(trackId: Long) {
        assertEquals(PlayerState.PAUSED, state())
        assertEquals(listOf(trackId), activeTrackIds())
        assertEquals(trackId, metadataTrackId())
        assertEquals(0L, playback().position)
        assertEquals(0, speaker.playCalls)
        assertEquals(speaker.switchToCalls.size, speaker.pauseCalls, "a cut-over starts the speaker; pause it again")

        request(SessionRequest.Play)
        assertEquals(PlayerState.PLAYING, state())
    }

    /** The tail plays, the silent generator isn't reported as a stall, and draining it ends the session. */
    private suspend fun DirectorHarness.assertPlaysOutTheTail() {
        assertEquals(PlayerState.ENDING, state())
        scheduler.advanceTimeBy(10_000L)
        assertEquals(PlayerState.ENDING, state(), "a finished render is not a stall")
        assertTrue(errors.isEmpty())
        emit(SpeakerEvent.Buffering(0L))
        assertEquals(PlayerState.STOPPED, state())
    }

    private fun DirectorHarness.holdTracks(): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        library.onGetTracks = {
            gate.await()
            library.tracks
        }
        return gate
    }

    /** A generator whose stop waits for its render to finish, as the real one does. */
    private class SlowStopGenerator(
        private val fake: FakeGenerator,
        private val stopping: CompletableDeferred<Unit>,
    ) : Generator by fake {
        override suspend fun stop() {
            fake.stop()
            stopping.await()
        }
    }
}
