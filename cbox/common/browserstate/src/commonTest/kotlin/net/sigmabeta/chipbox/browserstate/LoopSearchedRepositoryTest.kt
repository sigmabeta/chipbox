package net.sigmabeta.chipbox.browserstate

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.models.Artist
import net.sigmabeta.chipbox.models.DEFAULT_LENGTH_MS
import net.sigmabeta.chipbox.models.Game
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.models.TrackLengthSource
import net.sigmabeta.chipbox.repository.Data
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.repository.fake.FakeRepository
import net.sigmabeta.sage.testing.FakeStorage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class LoopSearchedRepositoryTest {

    private val storage = FakeStorage()
    private val server = Server()
    private val searches = StorageLoopSearchStore(storage, BrowserStateEvents())
    private val library = LoopSearchedRepository(server, searches)

    @Test
    fun `every read has the saved length, also on nested tracks`() = runTest {
        search()

        val reads: Map<String, suspend () -> List<Track>> = mapOf(
            "getAllArtists" to { library.getAllArtists().settled().tracksOfArtists() },
            "getAllGames" to { library.getAllGames().settled().tracksOfGames() },
            "getAllTracks" to { library.getAllTracks().settled() },
            "getTracksByIds" to { library.getTracksByIds(listOf(7L)).settled() },
            "getGamesByIds" to { library.getGamesByIds(listOf(1L)).settled().tracksOfGames() },
            "getArtistsByIds" to { library.getArtistsByIds(listOf(1L)).settled().tracksOfArtists() },
            "getTracksForGame" to { library.getTracksForGame(1L) },
            "getTracksForArtist" to { library.getTracksForArtist(1L) },
            "getTracksForPlatform" to { library.getTracksForPlatform(Platform.OTHER) },
            "getGamesForPlatform" to { library.getGamesForPlatform(Platform.OTHER).settled().tracksOfGames() },
            "getRecentlyAddedGames" to { library.getRecentlyAddedGames(1, 1L).settled().tracksOfGames() },
            "getUnplayedGames" to { library.getUnplayedGames(emptyList(), 1).settled().tracksOfGames() },
            "searchGames" to { library.searchGames("").settled().tracksOfGames() },
            "searchSongs" to { library.searchSongs("").settled() },
            "searchArtists" to { library.searchArtists("").settled().tracksOfArtists() },
            "getGame" to { listOfNotNull(library.getGame(1L).settled()).tracksOfGames() },
            "getArtist" to { listOfNotNull(library.getArtist(1L).settled()).tracksOfArtists() },
            "getTrack" to { listOfNotNull(library.getTrack(7L)) },
            "getRandomTrack" to { listOfNotNull(library.getRandomTrack()) },
            "getRandomGame" to { listOfNotNull(library.getRandomGame()).tracksOfGames() },
            "getRandomArtist" to { listOfNotNull(library.getRandomArtist()).tracksOfArtists() },
            "getGameAtIndex" to { listOfNotNull(library.getGameAtIndex(0)).tracksOfGames() },
        )
        for ((name, read) in reads) {
            val tracks = read().allNested()
            assertTrue(tracks.isNotEmpty(), name)
            for (track in tracks) {
                assertEquals(97_000L, track.trackLengthMs, name)
                assertEquals(TrackLengthSource.DETECTED, track.lengthSource, name)
                assertEquals(1, track.loopDetectorVersion, name)
            }
        }
    }

    @Test
    fun `an open list follows a save without asking the server again`() = runTest {
        val lists = open(library.getAllTracks())
        val games = open(library.getGame(1L))
        val requests = server.requests

        assertTrue(search())

        assertEquals(listOf(DEFAULT_LENGTH_MS, 97_000L), lists.lengths { it.single().trackLengthMs })
        assertEquals(listOf(DEFAULT_LENGTH_MS, 97_000L), games.lengths { it?.tracks?.single()?.trackLengthMs })
        assertEquals(requests + 1, server.requests, "only the searched track was read")
    }

    @Test
    fun `an open list does not emit again when a save changes nothing in it`() = runTest {
        search()
        val list = open(library.getAllTracks())
        val before = list.size

        search()
        val stored = LoopSearchEntry(99L, 0, "Other".hashCode(), "1-1", 1, 60_000L)
        StorageLoopSearchStore(storage, BrowserStateEvents()).save(stored)

        assertEquals(before, list.size)
    }

    @Test
    fun `a failure and an empty answer pass through`() = runTest {
        for (answer in listOf(Data.Failed("no server"), Data.Empty)) {
            server.songs = answer
            assertEquals(answer, library.getAllTracks().first { it !is Data.Loading })
        }
    }

    @Test
    fun `a result is not applied when the id became another song or file while the search ran`() = runTest {
        val opened = checkNotNull(library.getTrack(7L))
        val rebuilt = listOf(
            server.track.copy(trackNumber = 5),
            server.track.copy(fileStamp = "10-21"),
            server.track.copy(title = "B"),
        )
        for (other in rebuilt) {
            server.track = other
            assertTrue(searches.save(opened, detectorVersion = 1, detectedLengthMs = 97_000L))

            assertEquals(DEFAULT_LENGTH_MS, library.getTrack(7L)?.trackLengthMs)
        }

        server.track = opened
        assertEquals(97_000L, library.getTrack(7L)?.trackLengthMs, "the song that was searched")
    }

    @Test
    fun `track ids leave out those whose saved length is under the minimum`() = runTest {
        server.ids = listOf(9L, 7L, 8L, 6L)
        save(trackId = 7L, detectedLengthMs = 9_999L)
        save(trackId = 8L, detectedLengthMs = 10_000L)
        save(trackId = 9L, detectedLengthMs = null)

        assertEquals(listOf(9L, 8L, 6L), library.getAllTrackIds(10_000L).settled())
        assertEquals(listOf(9L, 7L, 8L, 6L), library.getAllTrackIds().settled(), "no minimum")
        assertEquals(listOf<Long?>(10_000L, null), server.minimums, "the server still applies its own lengths")
    }

    @Test
    fun `track ids are empty when every saved length is under the minimum`() = runTest {
        server.ids = listOf(7L)
        save(trackId = 7L, detectedLengthMs = 9_999L)

        assertEquals(Data.Empty, library.getAllTrackIds(10_000L).first { it !is Data.Loading })
    }

    private suspend fun save(trackId: Long, detectedLengthMs: Long?) = assertTrue(
        searches.save(LoopSearchEntry(trackId, 3, "Track $trackId".hashCode(), STAMP, 1, detectedLengthMs)),
    )

    /** Opens the track as the player does and saves a loop search of it. */
    private suspend fun search(): Boolean {
        val track = checkNotNull(library.getTrack(7L))
        return searches.save(track, detectorVersion = 1, detectedLengthMs = 97_000L)
    }

    private fun <T> TestScope.open(read: Flow<Data<T>>): List<Data<T>> {
        val emissions = mutableListOf<Data<T>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { read.collect { emissions += it } }
        return emissions
    }

    private fun <T> List<Data<T>>.lengths(lengthOf: (T) -> Long?) =
        filterIsInstance<Data.Succeeded<T>>().map { lengthOf(it.data) }

    private suspend fun <T> Flow<Data<T>>.settled(): T =
        (first { it !is Data.Loading } as Data.Succeeded).data

    private fun List<Game>.tracksOfGames(): List<Track> =
        flatMap { it.tracks.orEmpty() + it.artists.orEmpty().tracksOfArtists() }

    private fun List<Artist>.tracksOfArtists(): List<Track> =
        flatMap { it.tracks.orEmpty() + it.games.orEmpty().tracksOfGames() }

    private fun List<Track>.allNested(): List<Track> =
        this + flatMap { listOfNotNull(it.game).tracksOfGames() + it.artists.orEmpty().tracksOfArtists() }

    /** Answers every read with one unsearched track, or a game or artist around it. */
    private class Server(private val base: Repository = FakeRepository(emptyMap())) : Repository by base {
        var requests = 0
        var track = Track(
            id = 7L,
            path = "/api/files/7",
            source = "file",
            title = "Track 7",
            trackLengthMs = DEFAULT_LENGTH_MS,
            trackNumber = 3,
            fadeLengthMs = 6_000L,
            game = null,
            artists = null,
            platform = Platform.OTHER,
            lengthSource = TrackLengthSource.DEFAULT,
            fileStamp = STAMP,
        )
        var songs: Data<List<Track>>? = null
        var ids = listOf(7L)
        val minimums = mutableListOf<Long?>()

        private val artist get() = Artist(1L, "Artist", null, tracks = listOf(track), games = listOf(plainGame))
        private val plainGame get() = Game(1L, "Game", null, artists = null, tracks = listOf(track))
        private val game get() = plainGame.copy(artists = listOf(artist))
        private val fullTrack get() = track.copy(game = game, artists = listOf(artist))

        private fun <T> answer(read: () -> T): Flow<Data<T>> = flow {
            emit(Data.Loading)
            requests++
            emit(Data.Succeeded(read()))
        }

        private fun songs(): Flow<Data<List<Track>>> =
            songs?.let { flow { emit(it) } } ?: answer { listOf(fullTrack) }

        private fun <T> once(value: T): T = value.also { requests++ }

        override fun getAllArtists(withTracks: Boolean, withGames: Boolean, limit: Int?, offset: Int) =
            answer { listOf(artist) }

        override fun getAllGames(withTracks: Boolean, withArtists: Boolean, limit: Int?, offset: Int) =
            answer { listOf(game) }

        override fun getAllTracks(withGame: Boolean, withArtists: Boolean, limit: Int?, offset: Int) = songs()
        override fun getAllTrackIds(minLengthMs: Long?): Flow<Data<List<Long>>> {
            minimums += minLengthMs
            return answer { ids }
        }
        override fun getTracksByIds(ids: List<Long>, withGame: Boolean, withArtists: Boolean) = songs()
        override fun getGamesByIds(ids: List<Long>, withTracks: Boolean, withArtists: Boolean) = answer { listOf(game) }
        override fun getArtistsByIds(ids: List<Long>, withTracks: Boolean, withGames: Boolean) =
            answer { listOf(artist) }

        override suspend fun getTracksForGame(id: Long, withGame: Boolean, withArtists: Boolean) =
            once(listOf(fullTrack))
        override suspend fun getTracksForArtist(id: Long, withGame: Boolean, withArtists: Boolean) =
            once(listOf(fullTrack))
        override suspend fun getTracksForPlatform(platform: Platform, withGame: Boolean, withArtists: Boolean) =
            once(listOf(fullTrack))

        override fun getGamesForPlatform(platform: Platform) = answer { listOf(game) }
        override fun getRecentlyAddedGames(limit: Int, withinMs: Long) = answer { listOf(game) }
        override fun getUnplayedGames(playedGameIds: List<Long>, limit: Int) = answer { listOf(game) }
        override fun searchGames(query: String) = answer { listOf(game) }
        override fun searchSongs(query: String) = songs()
        override fun searchArtists(query: String) = answer { listOf(artist) }
        override fun getGame(id: Long, withTracks: Boolean, withArtists: Boolean): Flow<Data<Game?>> = answer { game }
        override fun getArtist(id: Long, withTracks: Boolean, withGames: Boolean): Flow<Data<Artist?>> =
            answer { artist }
        override suspend fun getTrack(id: Long, withGame: Boolean, withArtists: Boolean): Track = once(fullTrack)
        override suspend fun getRandomTrack(): Track = once(fullTrack)
        override suspend fun getRandomGame(): Game = once(game)
        override suspend fun getRandomArtist(): Artist = once(artist)
        override suspend fun getGameAtIndex(index: Int): Game = once(game)
    }

    private companion object {
        const val STAMP = "10-20"
    }
}
