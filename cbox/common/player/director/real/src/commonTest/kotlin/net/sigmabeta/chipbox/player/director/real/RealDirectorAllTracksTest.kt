package net.sigmabeta.chipbox.player.director.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.favorites.fake.FakeFavoritesRepository
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.generator.fake.FakeGenerator
import net.sigmabeta.chipbox.player.speaker.fake.FakeSpeaker
import net.sigmabeta.chipbox.playlists.fake.FakePlaylistsRepository
import net.sigmabeta.chipbox.repository.Data
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.repository.fake.FakeRepository
import net.sigmabeta.chipbox.settings.fake.FakeChipboxSettingsManager
import net.sigmabeta.sage.logging.BluntHatchet

/**
 * All Tracks sessions resolve their ids through [Repository.getAllTrackIds] and never hydrate the
 * full track list. Covers starting position, shuffle-with-short-skipped, the all-short fallback,
 * and the unchanged "session never starts" behaviour for an empty or failed library read.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RealDirectorAllTracksTest {

    private val tracks = listOf(
        trackOf(1L, 60_000L),
        trackOf(2L, 5_000L),
        trackOf(3L, 9_999L),
        trackOf(4L, 10_000L),
        trackOf(5L, 20_000L),
    )

    @Test
    fun `All Tracks starts at the requested position from the id-only read`() = runTest {
        val repo = ScriptedRepository { flowOf(Data.Loading, Data.Succeeded(listOf(1L, 2L, 3L))) }
        val (director, gen, _) = newDirector(repo)

        director.request(SessionRequest.Start(allTracksSession(startingPosition = 2)))

        assertEquals(listOf(3L), gen.startTrackCalls)
        assertEquals(listOf(1L, 2L, 3L), director.setlistState().first().map { it.trackId })
        assertEquals(listOf<Long?>(null), repo.idRequests, "unshuffled All Tracks has no length filter")
        assertEquals(0, repo.getAllTracksCalls, "All Tracks must not hydrate the full catalog")
        director.release()
    }

    @Test
    fun `shuffled All Tracks skips short tracks through the id-only length filter`() = runTest {
        val repo = ScriptedRepository { minLengthMs ->
            val ids = tracks
                .filter { minLengthMs == null || it.trackLengthMs >= minLengthMs }
                .map { it.id }
            flowOf(Data.Loading, Data.Succeeded(ids))
        }
        val (director, gen, _) = newDirector(repo)

        director.request(SessionRequest.Start(allTracksSession(shuffled = true, startingPosition = 0)))

        val setlist = director.setlistState().first().map { it.trackId }
        assertEquals(listOf<Long?>(10_000L), repo.idRequests)
        assertEquals(setOf(1L, 4L, 5L), setlist.toSet())
        assertEquals(3, setlist.size, "the 9999 ms and 5000 ms tracks are dropped")
        assertEquals(listOf(setlist.first()), gen.startTrackCalls)
        director.release()
    }

    @Test
    fun `all-short shuffled All Tracks falls back to the unfiltered ids`() = runTest {
        val allShort = listOf(trackOf(1L, 5_000L), trackOf(2L, 9_999L))
        val repo = ScriptedRepository { minLengthMs ->
            if (minLengthMs == null) {
                flowOf(Data.Loading, Data.Succeeded(allShort.map { it.id }))
            } else {
                flowOf(Data.Loading, Data.Empty)
            }
        }
        val (director, gen, _) = newDirector(repo)

        director.request(SessionRequest.Start(allTracksSession(shuffled = true, startingPosition = 0)))

        val setlist = director.setlistState().first().map { it.trackId }
        assertEquals(listOf<Long?>(10_000L, null), repo.idRequests)
        assertEquals(setOf(1L, 2L), setlist.toSet())
        assertEquals(listOf(setlist.first()), gen.startTrackCalls)
        director.release()
    }

    @Test
    fun `empty library ends an All Tracks session in an error`() = runTest {
        val repo = ScriptedRepository { minLengthMs ->
            if (minLengthMs == null) {
                flow {
                    emit(Data.Loading)
                    emit(Data.Empty)
                    awaitCancellation()
                }
            } else {
                flowOf(Data.Loading, Data.Empty)
            }
        }
        val (director, gen, speaker) = newDirector(repo)

        director.request(SessionRequest.Start(allTracksSession(shuffled = true, startingPosition = 0)))

        assertEquals(listOf<Long?>(10_000L, null), repo.idRequests)
        assertEquals(null, director.sessionState().first())
        assertTrue(gen.startTrackCalls.isEmpty())
        assertTrue(speaker.playCalls == 0)
        assertEquals(PlayerState.ERROR, director.playbackState().first().state)
        director.release()
    }

    @Test
    fun `failed read ends an All Tracks session in an error`() = runTest {
        val repo = ScriptedRepository {
            flow {
                emit(Data.Loading)
                emit(Data.Failed("database unavailable"))
                awaitCancellation()
            }
        }
        val (director, gen, speaker) = newDirector(repo)

        director.request(SessionRequest.Start(allTracksSession(startingPosition = 0)))

        assertEquals(listOf<Long?>(null), repo.idRequests)
        assertEquals(null, director.sessionState().first())
        assertTrue(gen.startTrackCalls.isEmpty())
        assertTrue(speaker.playCalls == 0)
        assertEquals(PlayerState.ERROR, director.playbackState().first().state)
        director.release()
    }

    @Test
    fun `failed filtered read does not fall back to the unfiltered read`() = runTest {
        val repo = ScriptedRepository { minLengthMs ->
            if (minLengthMs == null) {
                flowOf(Data.Loading, Data.Succeeded(listOf(1L, 4L, 5L)))
            } else {
                flow {
                    emit(Data.Loading)
                    emit(Data.Failed("database unavailable"))
                    awaitCancellation()
                }
            }
        }
        val (director, gen, _) = newDirector(repo)

        director.request(SessionRequest.Start(allTracksSession(shuffled = true, startingPosition = 0)))

        assertEquals(listOf<Long?>(10_000L), repo.idRequests)
        assertEquals(null, director.sessionState().first())
        assertTrue(gen.startTrackCalls.isEmpty())
        director.release()
    }

    private fun allTracksSession(
        shuffled: Boolean = false,
        startingPosition: Int = 0,
    ): Session = Session(
        type = SessionType.ALL_TRACKS,
        contentId = 0L,
        startingPosition = startingPosition,
        shuffled = shuffled,
    )

    private fun TestScope.newDirector(repository: Repository): DirectorBundle {
        val gen = FakeGenerator()
        val speaker = FakeSpeaker()
        val director = RealDirector(
            generator = gen,
            speaker = speaker,
            repository = repository,
            playlistsRepository = FakePlaylistsRepository(),
            favoritesRepository = FakeFavoritesRepository(),
            settingsManager = FakeChipboxSettingsManager(initialShuffleSkipsShortTracks = true),
            hatchet = BluntHatchet(),
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            stallClockMs = { testScheduler.currentTime },
        )
        return DirectorBundle(director, gen, speaker)
    }

    private data class DirectorBundle(
        val director: RealDirector,
        val generator: FakeGenerator,
        val speaker: FakeSpeaker,
    )

    private class ScriptedRepository(
        private val read: (Long?) -> Flow<Data<List<Long>>>,
    ) : Repository by FakeRepository(emptyMap()) {
        val idRequests = mutableListOf<Long?>()
        var getAllTracksCalls = 0

        override fun getAllTrackIds(minLengthMs: Long?): Flow<Data<List<Long>>> {
            idRequests += minLengthMs
            return read(minLengthMs)
        }

        override fun getAllTracks(
            withGame: Boolean,
            withArtists: Boolean,
            limit: Int?,
            offset: Int,
        ): Flow<Data<List<Track>>> {
            getAllTracksCalls++
            error("getAllTracks must not be called for an All Tracks session")
        }
    }

    private fun trackOf(id: Long, trackLengthMs: Long): Track = Track(
        id = id,
        path = "/library/$id.psf",
        source = "test",
        title = "Track $id",
        trackLengthMs = trackLengthMs,
        trackNumber = 0,
        fadeLengthMs = 0L,
        game = null,
        artists = null,
        platform = Platform.OTHER,
    )
}
