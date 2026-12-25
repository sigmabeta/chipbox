package net.sigmabeta.chipbox.player.director.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.common.PlaybackErrorReason
import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.generator.GeneratorEvent
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent
import net.sigmabeta.chipbox.playlists.PlaylistsRepository
import net.sigmabeta.chipbox.playlists.fake.FakePlaylistsRepository
import net.sigmabeta.chipbox.repository.Data

/**
 * Sessions whose track list has to be loaded first (albums, artists, playlists, favorites, All
 * Tracks): a list that can't be loaded ends in a visible error, and nothing from the outgoing
 * session, nor a late restore, plays in its place.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RealDirectorSetlistLoadTest {

    // ---- lists that can't be played ----

    @Test
    fun `an album that fails to load ends the old session in an error`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.library.onGetTracks = { throw IllegalStateException("Failed to fetch") }

        harness.request(SessionRequest.Start(listSession(SessionType.GAME)))

        harness.assertNothingToPlay()
        harness.release()
    }

    @Test
    fun `an album that fails to load is an error with nothing playing`() = runTest {
        val harness = DirectorHarness(this)
        harness.library.onGetTracks = { throw IllegalStateException("Failed to fetch") }

        harness.request(SessionRequest.Start(listSession(SessionType.GAME)))

        assertEquals(PlayerState.ERROR, harness.state())
        assertEquals(1, harness.errors.size)
        harness.release()
    }

    @Test
    fun `an empty artist ends the old session in an error`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.library.onGetTracks = { emptyList() }

        harness.request(SessionRequest.Start(listSession(SessionType.ARTIST)))

        harness.assertNothingToPlay()
        harness.release()
    }

    @Test
    fun `empty favorites end the old session in an error`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)

        harness.request(SessionRequest.Start(listSession(SessionType.FAVORITES, shuffled = true)))

        harness.assertNothingToPlay()
        harness.release()
    }

    @Test
    fun `a playlist that fails to load ends the old session in an error`() = runTest {
        val playlists = object : PlaylistsRepository by FakePlaylistsRepository() {
            override fun trackIds(playlistId: Long): Flow<List<Long>> = flow { throw IllegalStateException("corrupt") }
        }
        val harness = DirectorHarness(this, playlists = playlists)
        harness.startPlaying(1L, 2L)

        harness.request(SessionRequest.Start(listSession(SessionType.PLAYLIST)))

        harness.assertNothingToPlay()
        harness.release()
    }

    @Test
    fun `All Tracks that fails to load ends the old session in an error`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.library.onGetTrackIds = {
            flow {
                emit(Data.Loading)
                emit(Data.Failed("offline"))
                awaitCancellation()
            }
        }

        harness.request(SessionRequest.Start(listSession(SessionType.ALL_TRACKS, shuffled = true)))

        harness.assertNothingToPlay()
        harness.release()
    }

    @Test
    fun `All Tracks that fails to load with nothing playing reports the error`() = runTest {
        val harness = DirectorHarness(this)
        harness.library.onGetTrackIds = { flowOf(Data.Loading, Data.Failed("offline")) }

        harness.request(SessionRequest.Start(listSession(SessionType.ALL_TRACKS)))

        assertEquals(listOf(PlaybackErrorReason.NO_TRACK_TO_PLAY), harness.errors.map { it.error.reason })
        harness.release()
    }

    @Test
    fun `a skip while the new list loads does not start the old session up again`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.holdTracks()
        harness.request(SessionRequest.Start(listSession(SessionType.GAME)))

        harness.request(SessionRequest.SkipForward)
        harness.request(SessionRequest.PlayPosition(1))

        assertEquals(listOf(1L), harness.generator.startTrackCalls)
        harness.release()
    }

    @Test
    fun `a starting position past the end of the list is an error`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)

        harness.request(SessionRequest.Start(listSession(SessionType.GAME).copy(startingPosition = 99)))

        harness.assertNothingToPlay()
        harness.release()
    }

    @Test
    fun `a starting track that isn't at the starting position still plays`() = runTest {
        val harness = DirectorHarness(this)

        harness.request(
            SessionRequest.Start(listSession(SessionType.ALL_TRACKS).copy(startingTrackId = 3L, startingPosition = 1)),
        )
        harness.emit(GeneratorEvent.Loading(3L))

        assertEquals(PlayerState.BUFFERING, harness.state())
        assertEquals(3L, harness.metadataTrackId())
        assertEquals(2, harness.currentPosition())
        harness.release()
    }

    // ---- the outgoing session while the list loads ----

    @Test
    fun `the old track ending while the new list loads does not start the old session's next track`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        val list = harness.holdTracks()
        harness.request(SessionRequest.Start(listSession(SessionType.GAME)))

        harness.emit(GeneratorEvent.TrackChange)
        assertEquals(listOf(1L), harness.generator.startTrackCalls)

        list.complete(Unit)
        assertEquals(listOf(1L, 1L), harness.generator.startTrackCalls, "the new session's first track")
        assertEquals(0, harness.currentPosition())
        harness.release()
    }

    @Test
    fun `a slow list is not a stall of the old session`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.holdTracks()
        harness.request(SessionRequest.Start(listSession(SessionType.GAME)))

        harness.emit(GeneratorEvent.Emitting(producedMs = 300L, trackId = 1L)) // left over from the stopped render
        harness.scheduler.advanceTimeBy(59_000L) // reading the list may take a minute

        assertEquals(listOf(1L), harness.generator.startTrackCalls)
        assertTrue(harness.errors.isEmpty())
        harness.release()
    }

    @Test
    fun `the last track playing out while the new list loads does not stop the new session`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L)
        harness.emit(GeneratorEvent.TrackChange)
        val list = harness.holdTracks()
        harness.request(SessionRequest.Start(listSession(SessionType.GAME)))

        harness.emit(SpeakerEvent.Buffering(500L))
        assertEquals(PlayerState.BUFFERING, harness.state())

        list.complete(Unit)
        assertEquals(listOf(1L), harness.speaker.switchToCalls)
        harness.release()
    }

    @Test
    fun `only the last session asked for starts when their lists load out of order`() = runTest {
        val harness = DirectorHarness(this)
        val list = harness.holdTracks()
        harness.request(SessionRequest.Start(listSession(SessionType.GAME)))

        harness.startPlaying(5L)
        list.complete(Unit)

        assertEquals(listOf(5L), harness.generator.startTrackCalls)
        assertEquals(listOf(5L), harness.setlist())
        harness.release()
    }

    @Test
    fun `stopping while the list loads keeps the session from starting`() = runTest {
        val harness = DirectorHarness(this)
        val list = harness.holdTracks()
        harness.request(SessionRequest.Start(listSession(SessionType.GAME)))

        harness.request(SessionRequest.Stop)
        list.complete(Unit)

        assertTrue(harness.generator.startTrackCalls.isEmpty())
        assertEquals(PlayerState.STOPPED, harness.state())
        harness.release()
    }

    @Test
    fun `play while the list loads does not restart the stopped session`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(5L)
        harness.request(SessionRequest.Stop)
        val list = harness.holdTracks()
        harness.request(SessionRequest.Start(listSession(SessionType.GAME)))

        harness.request(SessionRequest.Play) // Android's media controller always follows a start with a play
        list.complete(Unit)

        assertEquals(listOf(5L, 1L), harness.generator.startTrackCalls)
        harness.release()
    }

    // ---- late restores ----

    @Test
    fun `a restore that arrives after stop and play leaves the playing track alone`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L)
        harness.request(SessionRequest.Stop)
        harness.request(SessionRequest.Play)

        harness.request(SessionRequest.Restore(savedSession(), positionMs = 30_000L))

        assertEquals(listOf(1L, 1L), harness.generator.startTrackCalls)
        assertEquals(listOf(1L), harness.setlist())
        harness.release()
    }

    @Test
    fun `a restore still loading its list when the user plays something is dropped`() = runTest {
        val harness = DirectorHarness(this)
        val list = harness.holdTracks()
        harness.request(SessionRequest.Restore(listSession(SessionType.GAME), positionMs = 30_000L))

        harness.startPlaying(5L)
        list.complete(Unit)

        assertEquals(PlayerState.PLAYING, harness.state())
        assertEquals(listOf(5L), harness.generator.startTrackCalls)
        assertEquals(listOf(5L), harness.setlist())
        harness.release()
    }

    @Test
    fun `a restore whose list fails to load leaves the app idle`() = runTest {
        val harness = DirectorHarness(this)
        harness.library.onGetTracks = { throw IllegalStateException("Failed to fetch") }

        harness.request(SessionRequest.Restore(listSession(SessionType.GAME), positionMs = 30_000L))

        assertEquals(PlayerState.IDLE, harness.state())
        assertTrue(harness.errors.isEmpty(), "the user asked for nothing, so nothing failed for them")
        harness.release()
    }

    private suspend fun DirectorHarness.assertNothingToPlay() {
        assertEquals(PlayerState.ERROR, state())
        assertEquals(PlaybackErrorReason.NO_TRACK_TO_PLAY, playback().error?.reason)
        assertEquals(listOf(PlaybackErrorReason.NO_TRACK_TO_PLAY), errors.map { it.error.reason })
        assertEquals(1, speaker.stopCalls, "the old track's tail doesn't play on behind the error")
        assertEquals(listOf(1L), generator.startTrackCalls)
        scheduler.advanceUntilIdle()
        assertEquals(1, errors.size, "no stall is reported afterwards")
    }

    private fun DirectorHarness.holdTracks(): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        library.onGetTracks = {
            gate.await()
            library.tracks
        }
        return gate
    }

    private fun savedSession(): Session =
        Session(type = SessionType.GAME, contentId = 1L, explicitSetlist = listOf(3L, 4L), startingTrackId = 4L)
}
