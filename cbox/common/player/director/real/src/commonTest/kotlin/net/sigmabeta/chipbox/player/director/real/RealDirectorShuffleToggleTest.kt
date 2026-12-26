package net.sigmabeta.chipbox.player.director.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.generator.GeneratorEvent
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent

/**
 * Toggling shuffle gives the tracks a session started with that setting would have, plus the
 * playing track, which never drops out of its own list.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RealDirectorShuffleToggleTest {

    // 2 and 3 are under the 10 s a shuffled list keeps.
    private val library = ScriptedLibrary(
        listOf(trackOf(1L), trackOf(2L, 5_000L), trackOf(3L, 9_999L), trackOf(4L), trackOf(5L)),
    )

    @Test
    fun `turning shuffle on drops the short tracks`() = runTest {
        for (type in LOADED_TYPES) {
            val harness = DirectorHarness(this, library)
            harness.request(SessionRequest.Start(listSession(type)))

            harness.request(SessionRequest.SetShuffled(true))

            assertEquals(listOf(1L, 4L, 5L), harness.setlist().sorted(), "$type")
            harness.release()
        }
    }

    @Test
    fun `turning shuffle off brings the short tracks back`() = runTest {
        for (type in LOADED_TYPES) {
            val harness = DirectorHarness(this, library)
            harness.request(SessionRequest.Start(listSession(type, shuffled = true)))

            harness.request(SessionRequest.SetShuffled(false))

            assertEquals(listOf(1L, 2L, 3L, 4L, 5L), harness.setlist(), "$type")
            harness.release()
        }
    }

    @Test
    fun `turning shuffle on keeps a short track that is playing`() = runTest {
        for (type in LOADED_TYPES) {
            val harness = DirectorHarness(this, library)
            harness.request(SessionRequest.Start(listSession(type).copy(startingPosition = 1)))

            harness.request(SessionRequest.SetShuffled(true))

            assertEquals(listOf(1L, 2L, 4L, 5L), harness.setlist().sorted(), "$type")
            assertEquals(2L, harness.setlist()[harness.currentPosition()!!], "$type: still the current track")
            harness.release()
        }
    }

    @Test
    fun `a shuffled session started on a short track includes it`() = runTest {
        val harness = DirectorHarness(this, library)

        val shuffled = listSession(SessionType.ALL_TRACKS, shuffled = true)
        harness.request(SessionRequest.Start(shuffled.copy(startingPosition = null, startingTrackId = 2L)))

        assertEquals(listOf(1L, 2L, 4L, 5L), harness.setlist().sorted())
        assertEquals(2L, harness.setlist()[harness.currentPosition()!!])
        harness.release()
    }

    @Test
    fun `an all-short album shuffles whole`() = runTest {
        val harness = DirectorHarness(this, ScriptedLibrary((1L..3L).map { trackOf(it, 5_000L) }))
        harness.request(SessionRequest.Start(listSession(SessionType.GAME)))

        harness.request(SessionRequest.SetShuffled(true))

        assertEquals(listOf(1L, 2L, 3L), harness.setlist().sorted())
        harness.release()
    }

    @Test
    fun `a track removed from favorites while it plays stays in the list`() = runTest {
        val harness = DirectorHarness(this, library)
        harness.favorites.trackIds.value = listOf(1L, 4L, 5L)
        harness.request(SessionRequest.Start(listSession(SessionType.FAVORITES)))
        harness.favorites.trackIds.value = listOf(4L, 5L)

        harness.request(SessionRequest.SetShuffled(true))

        assertEquals(listOf(1L, 4L, 5L), harness.setlist().sorted())
        assertEquals(1L, harness.setlist()[harness.currentPosition()!!])
        harness.release()
    }

    @Test
    fun `a track removed from favorites stays while its end is heard and the next is rendered`() = runTest {
        val harness = DirectorHarness(this, library)
        harness.favorites.trackIds.value = listOf(1L, 4L, 5L)
        harness.request(SessionRequest.Start(listSession(SessionType.FAVORITES)))
        harness.load(1L)
        harness.emit(GeneratorEvent.TrackChange) // on to track 4
        harness.favorites.trackIds.value = listOf(4L, 5L)

        harness.request(SessionRequest.SetShuffled(true))

        assertEquals(listOf(1L, 4L, 5L), harness.setlist().sorted())
        assertEquals(listOf(1L), harness.activeTrackIds())
        harness.release()
    }

    @Test
    fun `a track rendered ahead while the list reloads leaves the one being heard the current one`() = runTest {
        val harness = DirectorHarness(this, library)
        harness.request(SessionRequest.Start(listSession(SessionType.GAME)))
        harness.load(1L)
        harness.emit(SpeakerEvent.Playing(0L))
        val list = CompletableDeferred<Unit>()
        library.onGetTracks = {
            list.await()
            library.tracks
        }

        harness.request(SessionRequest.SetShuffled(true))
        harness.emit(GeneratorEvent.TrackChange) // on to track 2, which is too short for the new list
        list.complete(Unit)

        val setlist = harness.setlist()
        assertEquals(listOf(1L, 4L, 5L), setlist.sorted())
        assertEquals(listOf(1L), harness.activeTrackIds())
        assertEquals(1L, setlist[harness.currentPosition()!!])

        harness.emit(SpeakerEvent.Buffering(0L)) // track 1 has played out
        val next = setlist.getOrNull(setlist.indexOf(1L) + 1)
        assertEquals(listOfNotNull(1L, 2L, next), harness.generator.startTrackCalls)
        assertEquals(listOf(next ?: 1L), harness.activeTrackIds())
        harness.release()
    }

    @Test
    fun `a list that fails to reload leaves the queue and the setting as they were`() = runTest {
        val harness = DirectorHarness(this, library)
        harness.request(SessionRequest.Start(listSession(SessionType.GAME)))
        library.onGetTracks = { throw IllegalStateException("Failed to fetch") }

        harness.request(SessionRequest.SetShuffled(true))

        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), harness.setlist())
        assertEquals(false, harness.director.sessionState().first()?.shuffled)
        harness.release()
    }

    private companion object {
        val LOADED_TYPES = listOf(
            SessionType.GAME,
            SessionType.ARTIST,
            SessionType.PLATFORM,
            SessionType.ALL_TRACKS,
        )
    }
}
