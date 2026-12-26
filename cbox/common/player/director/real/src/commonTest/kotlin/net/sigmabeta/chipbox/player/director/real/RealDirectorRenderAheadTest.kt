package net.sigmabeta.chipbox.player.director.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.common.RepeatMode
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.generator.GeneratorEvent
import net.sigmabeta.chipbox.player.persistence.fake.FakePlaybackSessionStore
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent

/**
 * Failures that come while the generator is a track ahead of what is heard: afterwards the queue
 * position, the highlighted slot and the saved session must all name one track.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RealDirectorRenderAheadTest {

    @Test
    fun `play after the next track failed ahead stays on that track when sought and saved`() = runTest {
        val harness = DirectorHarness(this)
        val store = FakePlaybackSessionStore()
        val persister = harness.persister(store)
        harness.startPlaying(1L, 2L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.emit(GeneratorEvent.Loading(2L))
        harness.emit(GeneratorEvent.Error("drive is asleep"))

        harness.request(SessionRequest.Play)
        harness.load(2L)
        harness.emit(SpeakerEvent.Playing(0L))
        harness.assertOnTrack(2L)
        harness.request(SessionRequest.Seek(40_000L))
        harness.speaker.currentPositionMsValue = 41_000L
        harness.emit(SpeakerEvent.Playing(41_000L))
        harness.request(SessionRequest.Pause)

        assertEquals(listOf(1L, 2L, 2L), harness.generator.startTrackCalls, "the seek is in the open track")
        assertEquals(2L to 41_000L, store.stored?.let { it.currentTrackId to it.positionMs })
        persister.release()
        harness.release()
    }

    @Test
    fun `play after the next track failed ahead of a paused seek returns to the sought track`() = runTest {
        val harness = DirectorHarness(this)
        val store = FakePlaybackSessionStore()
        val persister = harness.persister(store)
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.Pause)
        harness.request(SessionRequest.Seek(30_000L))
        harness.emit(GeneratorEvent.TrackChange)
        harness.emit(GeneratorEvent.Loading(2L))
        harness.emit(GeneratorEvent.Error("drive is asleep"))

        harness.request(SessionRequest.Play)
        harness.assertOnTrack(1L)
        harness.load(1L)
        harness.speaker.currentPositionMsValue = 31_000L
        harness.emit(SpeakerEvent.Playing(31_000L))
        harness.request(SessionRequest.Pause)

        assertEquals(listOf(30_000L), harness.generator.seekCalls)
        assertEquals(1L to 31_000L, store.stored?.let { it.currentTrackId to it.positionMs })
        persister.release()
        harness.release()
    }

    @Test
    fun `a paused seek is kept when the next track fails ahead`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, 3L)
        harness.request(SessionRequest.Pause)
        harness.request(SessionRequest.Seek(30_000L))
        harness.emit(GeneratorEvent.TrackChange)
        harness.emit(GeneratorEvent.Loading(2L))
        harness.emit(GeneratorEvent.Error("drive is asleep"))

        assertEquals(PlayerState.PAUSED, harness.state())
        assertEquals(30_000L, harness.playback().position)
        assertEquals(listOf(1L), harness.activeTrackIds())
        harness.request(SessionRequest.Play)
        harness.load(1L)
        harness.emit(SpeakerEvent.Playing(30_000L))
        assertEquals(listOf(30_000L), harness.generator.seekCalls)
        harness.assertOnTrack(1L)

        harness.emit(GeneratorEvent.TrackChange)
        harness.emit(GeneratorEvent.Loading(2L))
        harness.emit(GeneratorEvent.Error("drive is asleep"))
        assertEquals(listOf(2L), harness.errors.map { it.track?.id }, "it is reported once it is reached")
        assertEquals(listOf(1L, 2L, 1L, 2L, 3L), harness.generator.startTrackCalls)
        harness.release()
    }

    @Test
    fun `the output failing is about the track being heard and play restarts that one`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, 3L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)

        harness.emit(SpeakerEvent.Error("the output stalled"))
        assertEquals(listOf(1L), harness.errors.map { it.track?.id })
        harness.request(SessionRequest.Play)

        harness.assertOnTrack(1L)
        harness.release()
    }

    @Test
    fun `play after a track's details couldn't be read restarts that track`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, 3L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)
        val reading = CompletableDeferred<Unit>()
        val read = harness.library.onGetTrack
        harness.library.onGetTrack = {
            reading.await()
            throw IllegalStateException("Failed to fetch")
        }
        harness.emit(SpeakerEvent.TrackChange(2L))
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(3L)
        reading.complete(Unit)
        assertEquals(PlayerState.ERROR, harness.state())

        harness.library.onGetTrack = read
        harness.request(SessionRequest.Play)

        harness.assertOnTrack(2L)
        harness.release()
    }

    // ---- the same track twice in a row ----

    @Test
    fun `a seek in the second of two identical tracks stays in it`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 1L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(1L)
        harness.emit(SpeakerEvent.TrackChange(1L))
        harness.emit(SpeakerEvent.Playing(0L))
        assertEquals(listOf(false, true), harness.director.setlistState().first().map { it.active })

        harness.request(SessionRequest.Seek(30_000L))

        assertEquals(listOf(1L, 1L), harness.generator.startTrackCalls, "the track is open; nothing is reloaded")
        assertEquals(listOf(30_000L), harness.generator.seekCalls)
        assertEquals(1, harness.currentPosition())
        harness.release()
    }

    @Test
    fun `repeat-one starting over stays on its copy of the track`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 1L, 2L)
        harness.request(SessionRequest.SetRepeatMode(RepeatMode.ONE))
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(1L)

        harness.emit(SpeakerEvent.TrackChange(1L))

        assertEquals(listOf(true, false, false), harness.director.setlistState().first().map { it.active })
        harness.release()
    }

    // ---- seeking past the end of a track ----

    @Test
    fun `a seek to the very end of a track goes on in the next one`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, 3L)

        harness.seekToTheEndAndCrossInto(2L)

        harness.assertOnTrack(2L)
        assertEquals(2L, harness.metadataTrackId())
        harness.request(SessionRequest.Seek(10_000L))
        assertEquals(listOf(1L, 2L), harness.generator.startTrackCalls, "the seek is in the open track")
        harness.release()
    }

    @Test
    fun `a seek to the very end of a track goes on in its next copy`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 1L)

        harness.seekToTheEndAndCrossInto(1L)

        assertEquals(listOf(false, true), harness.director.setlistState().first().map { it.active })
        harness.release()
    }

    @Test
    fun `a seek to the very end of the queue goes on at its start with repeat-all`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, position = 1)
        harness.request(SessionRequest.SetRepeatMode(RepeatMode.ALL))

        harness.seekToTheEndAndCrossInto(1L)

        harness.assertOnTrack(1L)
        assertEquals(1L, harness.metadataTrackId())
        harness.release()
    }

    @Test
    fun `a seek to the very end of a repeated track stays on its copy`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 1L)
        harness.request(SessionRequest.SetRepeatMode(RepeatMode.ONE))

        harness.seekToTheEndAndCrossInto(1L)

        assertEquals(listOf(true, false), harness.director.setlistState().first().map { it.active })
        harness.release()
    }

    @Test
    fun `going back to the start of a track doesn't read its details again`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.library.onGetTrack = { throw IllegalStateException("Failed to fetch") }

        harness.request(SessionRequest.Seek(0L))
        harness.emit(SpeakerEvent.TrackChange(1L))
        harness.emit(SpeakerEvent.Playing(0L))

        assertEquals(PlayerState.PLAYING, harness.state())
        harness.release()
    }

    /** The generator has nothing left of the current track, so the first the speaker gets is [next]. */
    private suspend fun DirectorHarness.seekToTheEndAndCrossInto(next: Long) {
        request(SessionRequest.Seek(60_000L))
        emit(GeneratorEvent.TrackChange)
        load(next)
        emit(SpeakerEvent.TrackChange(next))
        emit(SpeakerEvent.Playing(0L))
    }

    // ---- ending while the generator is ahead ----

    @Test
    fun `play after a stop restarts the track that was heard`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, 3L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)

        harness.request(SessionRequest.Stop)
        harness.request(SessionRequest.Play)

        harness.assertOnTrack(1L)
        harness.release()
    }

    @Test
    fun `play after a session that couldn't start restarts the track that was heard`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, 3L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)
        harness.library.onGetTracks = { emptyList() }

        harness.request(SessionRequest.Start(listSession(SessionType.GAME)))
        assertEquals(PlayerState.ERROR, harness.state())
        harness.request(SessionRequest.Play)

        harness.assertOnTrack(1L)
        harness.release()
    }

    @Test
    fun `the last track failing ahead ends on that track and tapping it tries it again`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.speaker.currentPositionMsValue = 59_000L
        harness.emit(GeneratorEvent.TrackChange)
        harness.emit(GeneratorEvent.Loading(2L))

        harness.emit(GeneratorEvent.Error("drive is asleep"))
        assertEquals(PlayerState.ERROR, harness.state())
        assertEquals(listOf(2L), harness.errors.map { it.track?.id })
        harness.assertOnTrack(2L)
        assertEquals(2L, harness.metadataTrackId())
        assertEquals(0L, harness.playback().position)

        harness.request(SessionRequest.PlayPosition(1))
        harness.load(2L)
        harness.emit(SpeakerEvent.Playing(0L))
        assertEquals(listOf(1L, 2L, 2L), harness.generator.startTrackCalls)
        assertEquals(PlayerState.PLAYING, harness.state())
        harness.release()
    }

    @Test
    fun `tapping the next track while it is rendered ahead goes to it`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, 3L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)

        harness.request(SessionRequest.PlayPosition(0))
        assertEquals(listOf(1L, 2L), harness.generator.startTrackCalls, "track 1 is playing already")
        harness.request(SessionRequest.PlayPosition(1))

        assertEquals(listOf(2L), harness.speaker.switchToCalls)
        harness.assertOnTrack(2L)
        harness.release()
    }

    @Test
    fun `the track being heard can't be removed while the next one is rendered`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, 3L)
        harness.emit(GeneratorEvent.TrackChange)

        harness.request(SessionRequest.RemoveTrack(0))

        assertEquals(listOf(1L, 2L, 3L), harness.setlist())
        assertEquals(listOf(1L), harness.activeTrackIds())
        harness.release()
    }

    @Test
    fun `a crossing into the next track reported after it was dropped goes on with the queue as shown`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, 3L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)
        harness.request(SessionRequest.Reorder(fromIndex = 2, toIndex = 1))
        assertEquals(listOf(1L), harness.speaker.playOutTrackCalls)

        harness.emit(SpeakerEvent.TrackChange(2L))
        assertEquals(emptyList(), harness.speaker.switchToCalls, "the output still holds the end of track 1")
        assertEquals(listOf(1L), harness.activeTrackIds())

        harness.emit(SpeakerEvent.Buffering(0L))
        harness.assertOnTrack(3L)
        assertEquals(listOf(3L), harness.speaker.switchToCalls)
        harness.release()
    }

    @Test
    fun `such a crossing just before a pause leaves the session paused`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, 3L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)
        harness.request(SessionRequest.Reorder(fromIndex = 2, toIndex = 1))
        harness.request(SessionRequest.Pause)

        harness.emit(SpeakerEvent.TrackChange(2L))
        assertEquals(PlayerState.PAUSED, harness.state())
        assertEquals(listOf(1L), harness.activeTrackIds())
        assertEquals(1L, harness.metadataTrackId())

        harness.request(SessionRequest.Play)
        harness.emit(SpeakerEvent.Buffering(0L))
        harness.assertOnTrack(3L)
        harness.release()
    }

    // ---- the end of the queue with nothing left to play ----

    @Test
    fun `a seek past the end of the last track stops`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L)

        harness.request(SessionRequest.Seek(60_000L))
        harness.emit(SpeakerEvent.Buffering(0L))
        harness.emit(GeneratorEvent.TrackChange)

        assertEquals(PlayerState.STOPPED, harness.state())
        assertEquals(1, harness.speaker.stopCalls)
        harness.release()
    }

    @Test
    fun `an underrun just before the end still plays what came after it`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L)

        harness.emit(SpeakerEvent.Buffering(59_000L))
        harness.emit(GeneratorEvent.Emitting(producedMs = 60_000L, trackId = 1L))
        harness.emit(GeneratorEvent.TrackChange)
        assertEquals(PlayerState.ENDING, harness.state())
        harness.emit(SpeakerEvent.Playing(59_000L))
        harness.emit(SpeakerEvent.Buffering(60_000L))

        assertEquals(PlayerState.STOPPED, harness.state())
        harness.release()
    }

    @Test
    fun `a last buffer reported only after it was played doesn't leave the end waiting`() = runTest {
        val harness = harnessAtTheEnd()

        harness.scheduler.advanceTimeBy(20_000L)

        assertEquals(PlayerState.STOPPED, harness.state())
        assertEquals(1, harness.speaker.stopCalls)
        harness.release()
    }

    @Test
    fun `a tail that is still being played isn't cut short`() = runTest {
        val harness = harnessAtTheEnd()

        repeat(5) {
            harness.scheduler.advanceTimeBy(10_000L)
            harness.emit(SpeakerEvent.Playing(59_000L))
        }
        assertEquals(PlayerState.ENDING, harness.state())
        harness.request(SessionRequest.Pause)
        harness.scheduler.advanceTimeBy(60_000L)
        assertEquals(PlayerState.PAUSED, harness.state())

        harness.request(SessionRequest.Play)
        harness.scheduler.advanceTimeBy(10_000L)
        assertEquals(PlayerState.ENDING, harness.state())
        harness.scheduler.advanceTimeBy(10_000L)
        assertEquals(PlayerState.STOPPED, harness.state())
        harness.release()
    }

    /** The speaker played the last buffer and ran dry before the generator got to report it. */
    private suspend fun TestScope.harnessAtTheEnd(): DirectorHarness {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L)
        harness.emit(SpeakerEvent.Buffering(59_000L))
        harness.emit(SpeakerEvent.Playing(59_000L))
        harness.emit(SpeakerEvent.Buffering(60_000L))
        harness.emit(GeneratorEvent.Emitting(producedMs = 60_000L, trackId = 1L))
        harness.emit(GeneratorEvent.TrackChange)
        assertEquals(PlayerState.ENDING, harness.state())
        return harness
    }

    @Test
    fun `a resumed session reported as a track change stays where it was`() = runTest {
        val harness = DirectorHarness(this)
        harness.request(SessionRequest.Restore(setlistSession(listOf(1L, 1L)), positionMs = 30_000L))
        harness.load(1L)
        harness.library.onGetTrack = { throw IllegalStateException("Failed to fetch") }

        harness.request(SessionRequest.Play)
        harness.emit(SpeakerEvent.TrackChange(1L))

        assertEquals(PlayerState.PLAYING, harness.state())
        assertEquals(30_000L, harness.playback().position)
        assertEquals(listOf(true, false), harness.director.setlistState().first().map { it.active })
        harness.release()
    }

    // ---- skips count from the track being heard ----

    @Test
    fun `next moves to the track rendered ahead from its start`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, 3L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)

        harness.request(SessionRequest.SkipForward)

        harness.assertOnTrack(2L)
        assertEquals(listOf(1L, 2L, 2L), harness.generator.startTrackCalls, "B starts again from its beginning")
        assertEquals(listOf(2L), harness.speaker.switchToCalls, "one switch to B, not on to C")
        assertEquals(0L, harness.playback().position)
        harness.release()
    }

    @Test
    fun `next is allowed while the next track is only rendered ahead`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)

        assertTrue(harness.playback().skipForwardAllowed, "track 2 is still ahead of what is heard")
        harness.request(SessionRequest.SkipForward)
        harness.assertOnTrack(2L)
        assertEquals(listOf(2L), harness.speaker.switchToCalls)

        harness.load(2L)
        harness.emit(SpeakerEvent.TrackChange(2L))
        harness.emit(SpeakerEvent.Playing(0L))
        assertFalse(harness.playback().skipForwardAllowed, "track 2 is the last one and is heard now")
        harness.release()
    }

    @Test
    fun `next from the last track wraps with repeat-all even when the first is rendered ahead`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, position = 1)
        harness.request(SessionRequest.SetRepeatMode(RepeatMode.ALL))
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(1L)

        harness.request(SessionRequest.SkipForward)

        harness.assertOnTrack(1L)
        assertEquals(listOf(1L), harness.speaker.switchToCalls)
        harness.release()
    }

    @Test
    fun `next goes to the second copy of a repeated track rendered ahead`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 1L, 2L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(1L)

        harness.request(SessionRequest.SkipForward)

        assertEquals(listOf(false, true, false), harness.director.setlistState().first().map { it.active })
        assertEquals(1, harness.currentPosition())
        assertEquals(1L, harness.generator.startTrackCalls.last())
        harness.release()
    }

    @Test
    fun `next while paused stays paused on the track rendered ahead`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, 3L)
        harness.request(SessionRequest.Pause)
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)

        harness.request(SessionRequest.SkipForward)

        assertEquals(PlayerState.PAUSED, harness.state())
        harness.assertOnTrack(2L)
        harness.release()
    }

    @Test
    fun `previous goes to the track before the one heard when the next is rendered ahead`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, 3L, position = 1)
        harness.speaker.currentPositionMsValue = 500L
        harness.emit(SpeakerEvent.Playing(500L))
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(3L)

        harness.request(SessionRequest.SkipBack)

        harness.assertOnTrack(1L)
        assertEquals(listOf(1L), harness.speaker.switchToCalls)
        harness.release()
    }

    @Test
    fun `previous restarts the first track when it is heard and the second is rendered ahead`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.speaker.currentPositionMsValue = 500L
        harness.emit(SpeakerEvent.Playing(500L))
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)

        harness.request(SessionRequest.SkipBack)
        harness.load(1L)

        harness.assertOnTrack(1L)
        assertEquals(listOf(1L, 2L, 1L), harness.generator.startTrackCalls)
        assertEquals(listOf(0L), harness.generator.seekCalls, "the first track restarts from its beginning")
        assertTrue(harness.speaker.switchToCalls.isEmpty(), "restarting an audible track doesn't switch the speaker")
        harness.release()
    }

    @Test
    fun `a pause right after a seek past the end holds the next track at its beginning`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.Seek(60_000L))
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)
        harness.emit(SpeakerEvent.TrackChange(2L))

        harness.request(SessionRequest.Pause)

        harness.assertOnTrack(2L)
        assertEquals(0L, harness.playback().position)
        harness.release()
    }
}
