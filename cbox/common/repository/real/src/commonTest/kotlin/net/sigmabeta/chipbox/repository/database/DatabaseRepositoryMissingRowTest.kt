package net.sigmabeta.chipbox.repository.database

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.database.dao.GameArtistDao
import net.sigmabeta.chipbox.database.dao.GameDao
import net.sigmabeta.chipbox.database.dao.TrackArtistDao
import net.sigmabeta.chipbox.database.dao.TrackDao
import net.sigmabeta.chipbox.database.fake.FakeDatabase
import net.sigmabeta.chipbox.entities.ArtistEntity
import net.sigmabeta.chipbox.entities.GameEntity
import net.sigmabeta.chipbox.entities.TrackEntity
import net.sigmabeta.chipbox.entities.joins.GameArtistJoin
import net.sigmabeta.chipbox.entities.joins.TrackArtistJoin
import net.sigmabeta.chipbox.models.Artist
import net.sigmabeta.chipbox.repository.Data
import net.sigmabeta.sage.logging.BluntHatchet

/**
 * A scan's prune can delete a row between a reload's id read and its row read. Hydration must leave
 * the vanished row out rather than throwing into the flow's catch, which would fail the screen and
 * close the flow until it is reopened.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DatabaseRepositoryMissingRowTest {

    @Test
    fun `a game deleted between the id read and the row read is left out and the flow stays open`() = runTest {
        val db = FakeDatabase()
        val artistId = db.artistDao.insert(ArtistEntity("Composer"))
        val keptId = db.gameDao.insert(GameEntity("Alpha", null, "/alpha", "sig"))
        val doomedId = db.gameDao.insert(GameEntity("Beta", null, "/beta", "sig"))
        db.gameArtistDao.insertAll(
            listOf(GameArtistJoin(keptId, artistId), GameArtistJoin(doomedId, artistId))
        )
        val repo = repo(db, gameArtistDao = DeletingGameArtistDao(db.gameArtistDao, db.gameDao, doomedId))

        val emissions = mutableListOf<Data<Artist?>>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            repo.getArtist(artistId, withTracks = false, withGames = true).collect { emissions += it }
        }
        testScheduler.advanceUntilIdle()

        val first = assertIs<Data.Succeeded<Artist?>>(
            emissions.firstOrNull { it !is Data.Loading },
            "expected success, got $emissions",
        )
        assertEquals(listOf(keptId), first.data?.games?.map { it.id })

        // The flow must stay open and emit again after a later change, not end on the missing row.
        emissions.clear()
        val newId = db.gameDao.insert(GameEntity("Gamma", null, "/gamma", "sig"))
        db.gameArtistDao.insertAll(listOf(GameArtistJoin(newId, artistId)))
        testScheduler.advanceUntilIdle()
        val second = assertNotNull(
            emissions.filterIsInstance<Data.Succeeded<Artist?>>().lastOrNull(),
            "$emissions",
        )
        assertEquals(listOf(keptId, newId), second.data?.games?.map { it.id })
        job.cancel()
    }

    @Test
    fun `an artist deleted between the id read and the row read is left out of a track`() = runTest {
        val db = FakeDatabase()
        val gameId = db.gameDao.insert(GameEntity("Game", null, "/g", "sig"))
        val trackId = db.trackDao.insert(TrackEntity("T0", "/g/0", "", 1_000L, 0, 0L, gameId))
        val artistId = db.artistDao.insert(ArtistEntity("Gone"))
        db.trackArtistDao.insertAll(listOf(TrackArtistJoin(trackId, artistId)))
        val repo = repo(db, trackArtistDao = DeletingArtistTrackArtistDao(db.trackArtistDao, db, artistId))

        val tracks = repo.getTracksForGame(gameId, withArtists = true)

        assertEquals(1, tracks.size)
        assertEquals(emptyList(), tracks[0].artists)
    }

    @Test
    fun `a track lookup leaves out a game deleted between the row reads`() = runTest {
        val db = FakeDatabase()
        val gameId = db.gameDao.insert(GameEntity("Game", null, "/g", "sig"))
        val trackId = db.trackDao.insert(TrackEntity("T0", "/g/0", "", 1_000L, 0, 0L, gameId))
        val repo = repo(db, trackDao = DeletingGameTrackDao(db.trackDao, db.gameDao, gameId))

        val track = repo.getTrack(trackId, withGame = true, withArtists = false)

        assertNotNull(track)
        assertNull(track.game)
    }

    private fun repo(
        db: FakeDatabase,
        gameArtistDao: GameArtistDao = db.gameArtistDao,
        trackArtistDao: TrackArtistDao = db.trackArtistDao,
        trackDao: TrackDao = db.trackDao,
    ) = DatabaseRepository(
        artistDao = db.artistDao,
        gameDao = db.gameDao,
        trackDao = trackDao,
        gameArtistDao = gameArtistDao,
        trackArtistDao = trackArtistDao,
        searchHistoryDao = db.searchHistoryDao,
        hatchet = BluntHatchet(),
        dispatcher = UnconfinedTestDispatcher(),
    )

    /** Deletes [gameId] right after its game ids were read, like a prune in between. */
    private class DeletingGameArtistDao(
        private val delegate: GameArtistDao,
        private val gameDao: GameDao,
        private var gameId: Long,
    ) : GameArtistDao by delegate {
        override suspend fun getGameIdsForArtist(artistId: Long): List<Long> {
            val ids = delegate.getGameIdsForArtist(artistId)
            val doomed = gameId
            if (doomed != 0L) {
                gameId = 0L
                gameDao.deleteByIds(listOf(doomed))
            }
            return ids
        }
    }

    /** Deletes [artistId] right after a track's artist ids were read. */
    private class DeletingArtistTrackArtistDao(
        private val delegate: TrackArtistDao,
        private val db: FakeDatabase,
        private var artistId: Long,
    ) : TrackArtistDao by delegate {
        override suspend fun getArtistIdsForTrack(trackId: Long): List<Long> {
            val ids = delegate.getArtistIdsForTrack(trackId)
            val doomed = artistId
            if (doomed != 0L) {
                artistId = 0L
                db.trackArtistJoins.removeAll { it.artistId == doomed }
                db.artists.remove(doomed)
            }
            return ids
        }
    }

    /** Deletes [gameId] right after the track row was read, so the game read finds it gone. */
    private class DeletingGameTrackDao(
        private val delegate: TrackDao,
        private val gameDao: GameDao,
        private var gameId: Long,
    ) : TrackDao by delegate {
        override suspend fun getTrackSync(trackId: Long): TrackEntity? {
            val track = delegate.getTrackSync(trackId)
            val doomed = gameId
            if (doomed != 0L) {
                gameId = 0L
                gameDao.deleteByIds(listOf(doomed))
            }
            return track
        }
    }
}
